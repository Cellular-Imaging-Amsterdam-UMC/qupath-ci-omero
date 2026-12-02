package qupath.ext.ciomero;

import javafx.concurrent.Task;
import javafx.scene.control.Alert;
import javafx.scene.control.ChoiceDialog;
import javafx.stage.Window;
import qupath.ext.cihcs.HcsPlateProvider;
import qupath.ext.omero.core.Client;
import qupath.ext.omero.core.apis.webclient.EntityType;
import qupath.ext.omero.gui.login.LoginForm;
import qupath.lib.images.servers.ImageServer;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class OmeroPlateProvider implements HcsPlateProvider {
    private record Choice(String name, long id) { @Override public String toString() { return name + " · " + id; } }
    private record Cached(Client client, long expires, Plate plate) {}
    private static final ConcurrentHashMap<URI, Cached> CACHE = new ConcurrentHashMap<>();

    @Override public boolean available() { return CIOmeroExtension.officialAvailable(); }
    @Override public String buttonLabel() { return "Open OMERO plate…"; }

    @Override public boolean supports(URI plate) {
        try { return OmeroSession.entity(plate).entityType() == EntityType.PLATE; }
        catch (IOException error) { return false; }
    }

    @Override public void choose(Window owner, Consumer<URI> selected) {
        var clients = Client.getClients();
        if (clients.isEmpty()) { connect(owner, client -> select(owner, client, selected)); return; }
        var choices = new ArrayList<>(clients.stream().map(client -> client.getApisHandler().getWebServerUri().toString()).toList());
        var newServer = "Connect to another server…";
        choices.add(newServer);
        var dialog = new ChoiceDialog<>(choices.getFirst(), choices);
        if (owner != null) dialog.initOwner(owner);
        dialog.setTitle("Open OMERO plate");
        dialog.setHeaderText("OMERO connection");
        dialog.setContentText("Server");
        dialog.showAndWait().ifPresent(choice -> {
            if (choice.equals(newServer)) connect(owner, client -> select(owner, client, selected));
            else select(owner, clients.get(choices.indexOf(choice)), selected);
        });
    }

    static void connect(Window owner, Consumer<Client> connected) {
        try { new LoginForm(owner, connected).show(); }
        catch (IOException error) { alert(owner, error); }
    }

    private static void select(Window owner, Client client, Consumer<URI> selected) {
        var task = new Task<List<Choice>>() {
            @Override protected List<Choice> call() throws Exception {
                try (var web = new OmeroWeb(client)) {
                    var choices = new ArrayList<Choice>();
                    for (var item : web.collection("api/v0/m/plates/")) {
                        var entry = item.getAsJsonObject();
                        choices.add(new Choice(entry.get("Name").getAsString(), entry.get("@id").getAsLong()));
                    }
                    return choices.stream().sorted(Comparator.comparing(Choice::name).thenComparingLong(Choice::id)).toList();
                }
            }
        };
        task.setOnFailed(event -> alert(owner, task.getException()));
        task.setOnSucceeded(event -> {
            var choices = task.getValue();
            if (choices.isEmpty()) { alert(owner, new IOException("No OMERO plates are visible to this account.")); return; }
            var dialog = new ChoiceDialog<>(choices.getFirst(), choices);
            if (owner != null) dialog.initOwner(owner);
            dialog.setTitle("Open OMERO plate");
            dialog.setHeaderText(client.getApisHandler().getWebServerUri().toString());
            dialog.setContentText("Plate");
            dialog.getDialogPane().setPrefWidth(530);
            dialog.showAndWait().ifPresent(pick -> {
                var uri = OmeroSession.link(client, EntityType.PLATE, pick.id());
                CACHE.remove(uri);
                selected.accept(uri);
            });
        });
        Thread.ofVirtual().name("ci-omero-list-plates").start(task);
    }

    @Override public Plate open(URI uri) throws IOException {
        var client = OmeroSession.connected(uri);
        var cached = CACHE.get(uri);
        if (cached != null && cached.client() == client && cached.expires() > System.nanoTime()) return cached.plate();
        synchronized (CACHE) {
            cached = CACHE.get(uri);
            if (cached != null && cached.client() == client && cached.expires() > System.nanoTime()) return cached.plate();
            CACHE.entrySet().removeIf(entry -> entry.getValue().expires() <= System.nanoTime());
            var value = load(client, OmeroSession.entity(uri).id());
            CACHE.put(uri, new Cached(client, System.nanoTime() + Duration.ofMinutes(2).toNanos(), value));
            return value;
        }
    }

    private static Plate load(Client client, long plateId) throws IOException {
        try (var web = new OmeroWeb(client)) {
            var meta = web.get("api/v0/m/plates/" + plateId + "/").getAsJsonObject("data");
            var storage = new ArrayList<Field>();
            var wells = OmeroSession.get(client.getApisHandler().getWellsFromPlate(plateId, -1, -1));
            var sorted = wells.stream().sorted(Comparator.comparingInt(qupath.ext.omero.core.apis.json.repositoryentities.serverentities.Well::getRow)
                    .thenComparingInt(qupath.ext.omero.core.apis.json.repositoryentities.serverentities.Well::getColumn)).toList();
            for (var well : sorted) {
                int index = 0;
                for (long id : well.getImageIds(-1)) storage.add(new Field(well.getRow(), well.getColumn(), index++, OmeroSession.link(client, EntityType.IMAGE, id)));
            }
            return new Plate(meta.get("Name").getAsString(), meta.get("Rows").getAsInt(), meta.get("Columns").getAsInt(), List.copyOf(storage));
        }
    }

    @Override public ImageServer<BufferedImage> openImage(URI image) throws IOException { return OmeroSession.image(image); }

    private static void alert(Window owner, Throwable error) {
        var alert = new Alert(Alert.AlertType.ERROR, error.getMessage());
        if (owner != null) alert.initOwner(owner);
        alert.setHeaderText("CI OMERO");
        alert.show();
    }
}
