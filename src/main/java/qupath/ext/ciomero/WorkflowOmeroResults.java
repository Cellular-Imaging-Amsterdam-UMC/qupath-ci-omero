package qupath.ext.ciomero;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import qupath.ext.omero.core.apis.webclient.EntityType;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

public final class WorkflowOmeroResults {
    private record Settings(URI target, boolean plots, boolean tables, boolean logs, boolean zarr, boolean annotations,
                            boolean detections, boolean rois, URI dataset, Path shared, String relative, URI roiImage) {
        boolean files() { return plots || tables || logs; }
    }
    private record RoiInput(long image, List<PathObject> objects) {}
    private record Attachment(String file, long annotationId) {}
    private record RoiReceipt(long imageId, int shapes) {}

    public static boolean available() {
        if (!CIOmeroExtension.officialAvailable()) return false;
        try {
            Class.forName("omero.gateway.Gateway", false, WorkflowOmeroResults.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError error) { return false; }
    }

    public static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample, JsonObject previous) {
        var dialog = new Dialog<JsonObject>();
        if (owner != null) dialog.initOwner(owner);
        dialog.setTitle("Send Results to OMERO");
        dialog.setHeaderText("Publish CI Workflow results");
        dialog.setResizable(true);
        var target = field(previous, "target", "https://server/webclient/?show=plate-123");
        var plots = option(previous, "plots", "Plot files (PNG and SVG)", true);
        var tables = option(previous, "tables", "Tables (CSV)", true);
        var logs = option(previous, "logs", "Analysis console output (.log)", true);
        var zarr = option(previous, "zarr", "OME-Zarr images via BIOMERO", false);
        var annotations = option(previous, "annotations", "Include annotation labels in OME-Zarr", true);
        var detections = option(previous, "detections", "Include detection labels in OME-Zarr", true);
        var rois = option(previous, "rois", "Send QuPath annotations and detections as OMERO ROIs", false);
        var roiImage = field(previous, "roiImage", "Optional image URL for one local project image");
        var dataset = field(previous, "dataset", "https://server/webclient/?show=dataset-123");
        var shared = field(previous, "shared", "Path to the shared folder as seen by this computer");
        var relative = field(previous, "relative", "Same folder relative to the BIOMERO data root (blank for the data root)");
        var images = new VBox(7, annotations, detections, labelled("Destination OMERO dataset URL", dataset),
                labelled("Local BIOMERO shared folder", shared), labelled("BIOMERO folder relative to the data root", relative));
        images.disableProperty().bind(zarr.selectedProperty().not());
        var roiTarget = labelled("ROI target URL for a local project image", roiImage);
        roiTarget.disableProperty().bind(rois.selectedProperty().not());
        var help = text("Connect Analysis Results for files. Connect Images or Annotations & detections for OME-Zarr and ROIs. " +
                "Sign in to the destination server in QuPath before running.");
        var error = text("");
        error.setStyle("-fx-text-fill: #cf6257;");
        var fields = new VBox(9, help, labelled("OMERO plate or dataset URL for files", target), plots, tables, logs,
                new Separator(), zarr, images, new Separator(), rois, roiTarget, error);
        fields.setPadding(new Insets(4));
        var scroll = new ScrollPane(fields);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(510);
        dialog.getDialogPane().setContent(scroll);
        dialog.getDialogPane().setPrefWidth(615);
        var save = new ButtonType("Save step", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(save, ButtonType.CANCEL);
        var config = new JsonObject();
        dialog.getDialogPane().lookupButton(save).addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            config.addProperty("target", target.getText().strip());
            for (var entry : Map.of("plots", plots, "tables", tables, "logs", logs, "zarr", zarr, "annotations", annotations,
                    "detections", detections, "rois", rois).entrySet()) config.addProperty(entry.getKey(), entry.getValue().isSelected());
            for (var entry : Map.of("dataset", dataset, "shared", shared, "relative", relative, "roiImage", roiImage).entrySet())
                config.addProperty(entry.getKey(), entry.getValue().getText().strip());
            try { validateRunSettings(config); }
            catch (Exception problem) { error.setText(problem.getMessage()); event.consume(); }
        });
        dialog.setResultConverter(button -> button == save ? config : null);
        return dialog.showAndWait().orElse(null);
    }

    private static VBox labelled(String prompt, TextField input) { return new VBox(3, text(prompt), input); }
    private static Label text(String value) { var label = new Label(value); label.setWrapText(true); return label; }
    private static TextField field(JsonObject settings, String key, String prompt) {
        var field = new TextField(value(settings, key));
        field.setPromptText(prompt);
        return field;
    }
    private static CheckBox option(JsonObject settings, String key, String title, boolean fallback) {
        var box = new CheckBox(title);
        box.setSelected(flag(settings, key, fallback));
        return box;
    }
    private static String value(JsonObject settings, String key) { return settings.has(key) ? settings.get(key).getAsString().strip() : ""; }
    private static boolean flag(JsonObject settings, String key, boolean fallback) { return settings.has(key) ? settings.get(key).getAsBoolean() : fallback; }

    public static void validateRunSettings(JsonObject settings) throws IOException { settings(settings); }

    private static Settings settings(JsonObject json) throws IOException {
        var url = value(json, "target");
        boolean plots = flag(json, "plots", true), tables = flag(json, "tables", true), logs = flag(json, "logs", true);
        boolean zarr = flag(json, "zarr", false), rois = flag(json, "rois", false);
        if (!(plots || tables || logs || zarr || rois)) throw new IOException("Choose at least one result type.");
        var target = url.isBlank() ? null : uri(url);
        if (plots || tables || logs) {
            if (target == null) throw new IOException("Enter a plate or dataset URL for result files.");
            var type = OmeroSession.entity(target).entityType();
            if (type != EntityType.PLATE && type != EntityType.DATASET) throw new IOException("The file destination must be an OMERO plate or dataset.");
        }
        URI dataset = null;
        Path shared = null;
        var relative = value(json, "relative").replace('\\', '/');
        if (zarr) {
            var destination = value(json, "dataset");
            dataset = destination.isBlank() ? target : uri(destination);
            if (dataset == null || OmeroSession.entity(dataset).entityType() != EntityType.DATASET)
                throw new IOException("Enter an OMERO dataset URL for OME-Zarr images.");
            var folder = value(json, "shared");
            if (folder.isBlank() || !Files.isDirectory(Path.of(folder))) throw new IOException("Choose an existing BIOMERO shared folder.");
            shared = Path.of(folder).toRealPath();
            if (relative.startsWith("/") || relative.contains(":") || List.of(relative.split("/", -1)).stream().anyMatch(part -> part.equals("..") || part.equals(".")))
                throw new IOException("The BIOMERO folder must be relative to its data root.");
            relative = relative.replaceAll("/+$", "");
        }
        URI roiImage = !rois || value(json, "roiImage").isBlank() ? null : uri(value(json, "roiImage"));
        if (roiImage != null && OmeroSession.entity(roiImage).entityType() != EntityType.IMAGE)
            throw new IOException("The ROI target must be an OMERO image URL.");
        URI server = null;
        for (var link : new URI[]{target, dataset, roiImage}) if (link != null) {
            var host = OmeroSession.server(link);
            if (server != null && !server.equals(host)) throw new IOException("Use destinations on the same OMERO server.");
            server = host;
        }
        return new Settings(target, plots, tables, logs, zarr, flag(json, "annotations", true), flag(json, "detections", true),
                rois, dataset, shared, relative, roiImage);
    }

    private static URI uri(String value) throws IOException {
        try { var id = URI.create(value); OmeroSession.server(id); return id; }
        catch (IllegalArgumentException error) { throw new IOException("Enter a valid OMERO URL.", error); }
    }

    public static String publish(QuPathGUI gui, Project<BufferedImage> project, List<ProjectImageEntry<BufferedImage>> entries,
                                 Map<String, Path> archives, JsonObject config, Path output, String workflow,
                                 BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        var settings = settings(config);
        if ((settings.zarr() || settings.rois()) && entries.isEmpty()) throw new IOException("Connect Images or Objects for image and ROI output.");
        var stem = "ci-" + safe(workflow, 38) + "-" + UUID.randomUUID().toString().substring(0, 12);
        var files = settings.files() && !archives.isEmpty() ? resultFiles(archives, output, settings, workflow, cancelled) : List.<Path>of();
        if (files.isEmpty() && !settings.zarr() && !settings.rois()) throw new IOException("The connected Analysis steps provided no selected result files.");
        var images = settings.zarr() ? exportImages(gui, project, entries, output, settings, cancelled, progress) : List.<Path>of();
        var rois = settings.rois() ? collectRois(entries, settings, cancelled) : List.<RoiInput>of();
        var destination = settings.target() != null ? settings.target() : settings.dataset() != null ? settings.dataset() : settings.roiImage();
        if (destination == null && !rois.isEmpty()) destination = source(entries.getFirst());
        if (destination == null) throw new IOException("Choose a destination OMERO server.");

        var uploaded = new ArrayList<Attachment>();
        var sent = new ArrayList<RoiReceipt>();
        var queued = new ArrayList<String>();
        var receipt = new JsonObject();
        receipt.addProperty("run", stem);
        receipt.addProperty("destination", destination.toASCIIString());
        receipt.addProperty("state", "Running");
        var json = new GsonBuilder().setPrettyPrinting().create();
        var record = output.resolve("omero-results.json");
        var client = OmeroSession.connected(destination);
        try (var transfer = new OmeroTransfer(client)) {
            if (!files.isEmpty()) {
                var target = transfer.destination(OmeroSession.entity(settings.target()));
                var spool = Files.createDirectory(output.resolve("attachments"));
                int count = 0;
                for (var file : files) {
                    check(cancelled);
                    var ext = extension(file);
                    var filename = stem + "-" + (++count) + "-" + safe(file.getFileName().toString().replaceFirst("\\.[^.]+$", ""), 95)
                            + (ext.equals("txt") ? ".log" : "." + ext);
                    var staged = Files.copy(file, spool.resolve(filename));
                    progress.accept(.5 + .35 * count / files.size(), "Uploading " + filename);
                    uploaded.add(new Attachment(filename, transfer.attach(target, staged, mime(ext), workflow)));
                }
            }
            for (var item : rois) {
                check(cancelled);
                progress.accept(.88, "Sending ROIs to OMERO image " + item.image());
                sent.add(new RoiReceipt(item.image(), transfer.sendRois(item.image(), item.objects(), cancelled)));
            }
            if (!images.isEmpty()) {
                check(cancelled);
                progress.accept(.94, "Submitting labelled OME-Zarr to BIOMERO");
                var paths = stageImages(images, stem, settings, cancelled);
                receipt.add("omeZarrStaged", json.toJsonTree(paths));
                transfer.submitZarr(paths, OmeroSession.entity(settings.dataset()));
                queued.addAll(paths);
                receipt.addProperty("zarrDataset", settings.dataset().toASCIIString());
            }
            receipt.addProperty("state", "Finished");
        } catch (Exception error) {
            receipt.addProperty("state", error instanceof CancellationException ? "Stopped" : "Failed");
            receipt.addProperty("error", error.getMessage());
            throw error;
        } finally {
            receipt.add("attachments", json.toJsonTree(uploaded));
            receipt.add("roiImages", json.toJsonTree(sent));
            receipt.add("omeZarrQueued", json.toJsonTree(queued));
            Files.writeString(record, json.toJson(receipt));
        }
        return uploaded.size() + " files attached · " + queued.size() + " OME-Zarr queued · "
                + sent.stream().mapToInt(RoiReceipt::shapes).sum() + " ROI shapes sent";
    }

    private static List<Path> resultFiles(Map<String, Path> archives, Path output, Settings options, String name,
                                          BooleanSupplier cancelled) throws Exception {
        var settings = new JsonObject();
        settings.addProperty("plots", options.plots());
        settings.addProperty("tables", options.tables());
        settings.addProperty("text", options.logs());
        settings.addProperty("images", false);
        var folder = Files.createDirectory(output.resolve("analysis"));
        invoke("SaveResults", "save", new Class<?>[]{Map.class, JsonObject.class, Path.class, String.class, BooleanSupplier.class, BiConsumer.class},
                archives, settings, folder, name, cancelled, (BiConsumer<Double, String>) (p, m) -> {});
        try (var paths = Files.walk(folder.resolve("results"))) {
            return paths.filter(Files::isRegularFile).filter(path -> List.of("png", "svg", "csv", "txt").contains(extension(path))).sorted().toList();
        }
    }

    private static List<Path> exportImages(QuPathGUI gui, Project<BufferedImage> project, List<ProjectImageEntry<BufferedImage>> entries,
                                           Path output, Settings options, BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        var settings = new JsonObject();
        settings.addProperty("images", true);
        settings.addProperty("annotations", options.annotations());
        settings.addProperty("detectionLabels", options.detections());
        var folder = Files.createDirectory(output.resolve("zarr"));
        invoke("ProjectExport", "run", new Class<?>[]{QuPathGUI.class, Project.class, List.class, JsonObject.class, Path.class,
                        BooleanSupplier.class, BiConsumer.class}, gui, project, entries, settings, folder, cancelled,
                (BiConsumer<Double, String>) (p, m) -> progress.accept(.45 * p, m));
        try (var paths = Files.walk(folder, 2)) {
            return paths.filter(path -> path.getFileName().toString().equals("image.ome.zarr") && Files.isDirectory(path)).sorted().toList();
        }
    }

    private static List<RoiInput> collectRois(List<ProjectImageEntry<BufferedImage>> entries, Settings options, BooleanSupplier cancelled) throws Exception {
        if (options.roiImage() != null && entries.size() != 1) throw new IOException("An explicit ROI target is only available for one routed image.");
        URI destination = options.target() == null ? options.dataset() : options.target();
        var result = new ArrayList<RoiInput>();
        for (var entry : entries) {
            check(cancelled);
            var ref = options.roiImage() == null ? source(entry) : options.roiImage();
            if (ref == null) throw new IOException("No OMERO image ID for " + entry.getImageName() + ". Specify its matching image URL to send ROIs.");
            if (destination != null && !OmeroSession.server(destination).equals(OmeroSession.server(ref)))
                throw new IOException("ROI images must belong to the destination OMERO server.");
            destination = ref;
            var data = entry.readImageData();
            try (var server = data.getServer(); var nativeImage = OmeroSession.image(ref)) {
                if (server.getWidth() != nativeImage.getWidth() || server.getHeight() != nativeImage.getHeight()
                        || server.nZSlices() != nativeImage.nZSlices() || server.nTimepoints() != nativeImage.nTimepoints())
                    throw new IOException("ROI image dimensions or Z/T planes do not match " + entry.getImageName() + ".");
                var objects = new ArrayList<PathObject>();
                objects.addAll(data.getHierarchy().getAnnotationObjects());
                objects.addAll(data.getHierarchy().getDetectionObjects());
                result.add(new RoiInput(OmeroSession.entity(ref).id(), List.copyOf(objects)));
            }
        }
        return List.copyOf(result);
    }

    private static URI source(ProjectImageEntry<BufferedImage> entry) {
        var linked = entry.getMetadata().get("OMERO image URI");
        if (linked != null) return URI.create(linked);
        for (var uri : entry.getServerBuilder().getURIs()) {
            try { if (OmeroSession.entity(uri).entityType() == EntityType.IMAGE) return uri; }
            catch (IOException ignored) { }
        }
        return null;
    }

    private static List<String> stageImages(List<Path> sources, String run, Settings options, BooleanSupplier cancelled) throws IOException {
        var folder = Files.createDirectory(options.shared().resolve(run));
        var relative = (options.relative().isBlank() ? "" : options.relative() + "/") + run + "/";
        var paths = new ArrayList<String>();
        for (var source : sources) {
            var name = run + "-" + safe(source.getParent().getFileName().toString(), 56) + ".ome.zarr";
            var target = folder.resolve(name);
            try (var members = Files.walk(source)) {
                for (var member : (Iterable<Path>) members::iterator) {
                    check(cancelled);
                    if (Files.isSymbolicLink(member)) throw new IOException("Unexpected symbolic link in OME-Zarr output.");
                    var destination = target.resolve(source.relativize(member));
                    if (Files.isDirectory(member)) Files.createDirectory(destination);
                    else Files.copy(member, destination);
                }
            }
            paths.add(relative + name);
        }
        return List.copyOf(paths);
    }

    private static void invoke(String type, String method, Class<?>[] args, Object... values) throws Exception {
        try { Class.forName("qupath.ext.cianalysis." + type).getMethod(method, args).invoke(null, values); }
        catch (ClassNotFoundException error) { throw new IOException("Install CI Analysis to export workflow results and OME-Zarr.", error); }
        catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        }
    }

    private static String safe(String value, int length) {
        var name = value.replaceAll("[^A-Za-z0-9_-]+", "-");
        return name.isBlank() ? "results" : name.substring(0, Math.min(length, name.length()));
    }
    private static String extension(Path file) { return file.getFileName().toString().replaceFirst("^.*\\.", "").toLowerCase(Locale.ROOT); }
    private static String mime(String extension) {
        return switch (extension) {
            case "png" -> "image/png";
            case "svg" -> "image/svg+xml";
            case "csv" -> "text/csv";
            default -> "text/plain";
        };
    }
    static void check(BooleanSupplier cancelled) { if (cancelled.getAsBoolean()) throw new CancellationException("OMERO publishing cancelled."); }
    private WorkflowOmeroResults() {}
}
