package qupath.ext.ciomero;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.control.Button;
import javafx.scene.control.MenuButton;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import javafx.stage.Window;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class OmeroSmoke {
    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory(Path.of(args[0]), "omero-offline-");
        check(WorkflowOmeroResults.available(), "Official OMERO extension and Ice are available");
        var plate = settings("plate");
        WorkflowOmeroResults.validateRunSettings(plate);
        WorkflowOmeroResults.validateRunSettings(settings("dataset"));
        rejects(() -> WorkflowOmeroResults.validateRunSettings(settings("image")), "plate or dataset");
        var unselected = settings("plate");
        List.of("plots", "tables", "logs").forEach(key -> unselected.addProperty(key, false));
        rejects(() -> WorkflowOmeroResults.validateRunSettings(unselected), "at least one result type");

        var analysis = Map.of("analysis-test", writeArchive(root.resolve("analysis.zip")));
        var all = Files.createDirectory(root.resolve("all"));
        rejects(() -> WorkflowOmeroResults.publish(analysis, plate, all, "Smoke test", () -> false, (p, m) -> {}),
                "using Extensions");
        check(extensions(all.resolve("analysis/results/analysis-test")).equals(Set.of("txt", "csv", "svg", "png")),
                "Only the selected console text, table and two plot formats are staged");
        try (var files = Files.walk(all)) {
            check(files.noneMatch(path -> path.getFileName().toString().contains("overlay")),
                    "Image overlays are excluded from OMERO attachments");
        }
        var receipt = JsonParser.parseString(Files.readString(all.resolve("omero-results.json"))).getAsJsonObject();
        check(receipt.get("state").getAsString().equals("Failed") && receipt.getAsJsonArray("attachments").isEmpty(),
                "Disconnected server produces a failure receipt without an upload");

        var tablesOnly = settings("dataset");
        tablesOnly.addProperty("plots", false);
        tablesOnly.addProperty("logs", false);
        var selected = Files.createDirectory(root.resolve("tables"));
        rejects(() -> WorkflowOmeroResults.publish(analysis, tablesOnly, selected, "Smoke test", () -> false, (p, m) -> {}),
                "using Extensions");
        check(extensions(selected.resolve("analysis/results/analysis-test")).equals(Set.of("csv")),
                "Unselected output types are excluded");
        recentServers();
        browserWithoutLogin();
        System.out.println("CI_OMERO_BROWSER_FILTERS_AND_ATTACHMENT_PREPARATION_OK");
        System.out.println("CI_OMERO_LAST_FIVE_ADDRESSES_AND_LOGIN_PREFILL_OK");
    }

    private static void recentServers() {
        var stored = new SimpleStringProperty("");
        var recent = new RecentOmeroServers(stored);
        for (int i = 1; i <= 6; i++)
            recent.remember(URI.create("https://server-" + i + ".example.invalid"));
        recent.remember(URI.create("https://demo:password@SERVER-3.example.invalid:443/?token=example#fragment"));
        var reopened = new RecentOmeroServers(stored);
        check(reopened.addresses().stream().map(URI::getHost).toList().equals(List.of(
                "server-3.example.invalid", "server-6.example.invalid", "server-5.example.invalid",
                "server-4.example.invalid", "server-2.example.invalid")),
                "Only the five most recent distinct addresses are retained");
        check(!stored.get().contains("password") && !stored.get().contains("token") && !stored.get().contains("fragment"),
                "The saved history contains no user info, query or fragment");
        recent.remember(URI.create("https://server-3.example.invalid:8443/subpath/"));
        check(reopened.addresses().getFirst().equals(URI.create("https://server-3.example.invalid:8443/subpath")),
                "Server ports and reverse-proxy paths are preserved");
        recent.remember(URI.create("file:///local"));
        check(reopened.addresses().getFirst().getPort() == 8443, "A non-HTTP URI is ignored");
    }

    private static void browserWithoutLogin() throws Exception {
        var test = new FutureTask<Void>(() -> {
            Platform.setImplicitExit(false);
            var address = URI.create("https://recent.example.invalid:8443/omero");
            RecentOmeroServers.INSTANCE.remember(address);
            OmeroPlateBrowser.show(null, uri -> { throw new AssertionError("A disconnected plate must not open"); });
            var stage = Window.getWindows().stream().filter(Stage.class::isInstance)
                    .map(Stage.class::cast).filter(window -> window.getTitle().contains("Plate browser"))
                    .findFirst().orElseThrow();
            try {
                var scene = stage.getScene().getRoot();
                check(scene.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                                .anyMatch(button -> button.getText().equals("Open plate") && button.isDisabled()),
                        "The browser cannot open a plate before login");
                var scopes = scene.lookupAll(".combo-box").stream().map(node -> node.getAccessibleText())
                        .collect(Collectors.toSet());
                check(scopes.containsAll(Set.of("Filter by group", "Filter by owner")),
                        "The browser exposes its group and owner filters");
                check(scene.lookup("#ci-omero-browser-search") != null, "The browser has a plate search field");
                var recent = (MenuButton) scene.lookup("#ci-omero-browser-recent-servers");
                check(recent.getItems().getFirst().getText().equals(address.toASCIIString()),
                        "The browser shows the last server address");
                var form = OmeroPlateProvider.loginForm(stage, address, client -> {
                    throw new AssertionError("The test does not sign in");
                });
                try {
                    var fields = form.getScene().getRoot().lookupAll(".text-field").stream()
                            .filter(TextField.class::isInstance).map(TextField.class::cast).toList();
                    check(fields.stream().anyMatch(field -> field.getText().equals(address.toASCIIString())),
                            "The official login form receives the selected address");
                    check(fields.stream().anyMatch(PasswordField.class::isInstance)
                                    && fields.stream().allMatch(field -> field.getText().isEmpty()
                                    || field.getText().equals(address.toASCIIString())),
                            "The official login form receives no saved username or password");
                } finally {
                    form.close();
                }
            } finally {
                stage.close();
            }
            return null;
        });
        Platform.startup(test);
        try { test.get(30, TimeUnit.SECONDS); }
        finally { Platform.exit(); }
    }

    private static JsonObject settings(String type) {
        var config = new JsonObject();
        config.addProperty("target", "https://example.invalid/webclient/?show=" + type + "-1");
        return config;
    }

    private static Set<String> extensions(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).map(path -> path.getFileName().toString())
                    .map(name -> name.substring(name.lastIndexOf('.') + 1)).collect(Collectors.toSet());
        }
    }

    private static Path writeArchive(Path path) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8)) {
            text(zip, "request.json", "{}");
            text(zip, "script.py", "print('Synthetic test')");
            text(zip, "script-text.txt", "Synthetic test\n");
            text(zip, "results/table.csv", "Object ID,Area\nsynthetic-1,12.5\n");
            text(zip, "results/plot.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"10\" height=\"8\"/>");
            for (var name : List.of("plot.png", "overlay.png")) {
                zip.putNextEntry(new ZipEntry("results/" + name));
                ImageIO.write(new BufferedImage(10, 8, BufferedImage.TYPE_INT_RGB), "png", zip);
                zip.closeEntry();
            }
            text(zip, "run.json", """
                    {"version":1,"started_at":"2026-01-01T00:00:00Z","python_version":"Python 3.12",
                     "exit_code":0,"script_output":true,"artifacts":[
                    {"kind":"table","title":"Table","path":"results/table.csv"},
                    {"kind":"plot","title":"Plot","path":"results/plot.png","svg":"results/plot.svg"},
                    {"kind":"image","title":"Overlay","path":"results/overlay.png"}]}
                    """);
        }
        return path;
    }

    private static void text(ZipOutputStream zip, String path, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void rejects(Checked task, String message) throws Exception {
        try {
            task.run();
        } catch (IOException error) {
            check(error.getMessage().contains(message), error.getMessage());
            return;
        }
        throw new AssertionError("Expected an error containing " + message);
    }

    private static void check(boolean passed, String label) {
        if (!passed) throw new AssertionError(label);
    }

    @FunctionalInterface
    private interface Checked { void run() throws Exception; }
}
