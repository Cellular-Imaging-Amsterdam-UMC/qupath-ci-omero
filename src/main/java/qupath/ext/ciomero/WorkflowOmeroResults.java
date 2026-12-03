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
    private record Settings(URI target, boolean plots, boolean tables, boolean logs) {}
    private record Attachment(String file, long annotationId) {}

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
        dialog.setTitle("Send to OMERO");
        dialog.setHeaderText("Send CI Analysis results");
        dialog.setResizable(true);
        var target = field(previous, "target", "https://server/webclient/?show=plate-123");
        var plots = option(previous, "plots", "Plot files (PNG and SVG)", true);
        var tables = option(previous, "tables", "Tables (CSV)", true);
        var logs = option(previous, "logs", "Analysis console output (.log)", true);
        var help = text("Connect Results from CI Analysis and sign in to the destination OMERO server in QuPath before running.");
        var error = text("");
        error.setStyle("-fx-text-fill: #cf6257;");
        var fields = new VBox(9, help, labelled("OMERO plate or dataset URL", target), plots, tables, logs, error);
        fields.setPadding(new Insets(4));
        dialog.getDialogPane().setContent(fields);
        dialog.getDialogPane().setPrefWidth(565);
        var save = new ButtonType("Save step", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(save, ButtonType.CANCEL);
        OmeroUi.decorate(dialog, OmeroUi.Glyph.SERVER, OmeroUi.Glyph.SAVE);
        var config = new JsonObject();
        dialog.getDialogPane().lookupButton(save).addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            config.addProperty("target", target.getText().strip());
            config.addProperty("plots", plots.isSelected());
            config.addProperty("tables", tables.isSelected());
            config.addProperty("logs", logs.isSelected());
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
        if (!(plots || tables || logs)) throw new IOException("Choose at least one result type.");
        if (url.isBlank()) throw new IOException("Enter a plate or dataset URL for result files.");
        var target = uri(url);
        var type = OmeroSession.entity(target).entityType();
        if (type != EntityType.PLATE && type != EntityType.DATASET)
            throw new IOException("The file destination must be an OMERO plate or dataset.");
        return new Settings(target, plots, tables, logs);
    }

    private static URI uri(String value) throws IOException {
        try { var id = URI.create(value); OmeroSession.server(id); return id; }
        catch (IllegalArgumentException error) { throw new IOException("Enter a valid OMERO URL.", error); }
    }

    public static String publish(Map<String, Path> archives, JsonObject config, Path output, String workflow,
                                 BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        var settings = settings(config);
        if (archives.isEmpty()) throw new IOException("The connected CI Analysis steps produced no results.");
        var files = resultFiles(archives, output, settings, workflow, cancelled);
        if (files.isEmpty()) throw new IOException("The connected CI Analysis steps produced no selected result files.");
        var stem = "ci-" + safe(workflow, 38) + "-" + UUID.randomUUID().toString().substring(0, 12);
        var uploaded = new ArrayList<Attachment>();
        var receipt = new JsonObject();
        receipt.addProperty("run", stem);
        receipt.addProperty("destination", settings.target().toASCIIString());
        receipt.addProperty("state", "Running");
        var json = new GsonBuilder().setPrettyPrinting().create();
        var record = output.resolve("omero-results.json");
        try (var transfer = new OmeroTransfer(OmeroSession.connected(settings.target()))) {
            var target = transfer.destination(OmeroSession.entity(settings.target()));
            var spool = Files.createDirectory(output.resolve("attachments"));
            int count = 0;
            for (var file : files) {
                check(cancelled);
                var ext = extension(file);
                var base = file.getFileName().toString().replaceFirst("[.][^.]+$", "");
                var filename = stem + "-" + (++count) + "-" + safe(base, 95) + (ext.equals("txt") ? ".log" : "." + ext);
                var staged = Files.copy(file, spool.resolve(filename));
                progress.accept(.5 + .45 * count / files.size(), "Uploading " + filename);
                uploaded.add(new Attachment(filename, transfer.attach(target, staged, mime(ext), workflow)));
            }
            receipt.addProperty("state", "Finished");
        } catch (Exception error) {
            receipt.addProperty("state", error instanceof CancellationException ? "Stopped" : "Failed");
            receipt.addProperty("error", error.getMessage());
            throw error;
        } finally {
            receipt.add("attachments", json.toJsonTree(uploaded));
            Files.writeString(record, json.toJson(receipt));
        }
        return uploaded.size() == 1 ? "1 file attached" : uploaded.size() + " files attached";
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

    private static void invoke(String type, String method, Class<?>[] args, Object... values) throws Exception {
        try { Class.forName("qupath.ext.cianalysis." + type).getMethod(method, args).invoke(null, values); }
        catch (ClassNotFoundException error) { throw new IOException("Install CI Analysis to export analysis results.", error); }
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
    private static void check(BooleanSupplier cancelled) { if (cancelled.getAsBoolean()) throw new CancellationException("OMERO publishing cancelled."); }
    private WorkflowOmeroResults() {}
}
