package qupath.ext.ciomero;

import javafx.scene.control.Alert;
import javafx.scene.control.MenuItem;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class OmeroPlateProvider implements HcsPlateProvider {
    private record Cached(Client client, long expires, Plate plate) {}
    private static final ConcurrentHashMap<URI, Cached> CACHE = new ConcurrentHashMap<>();

    @Override public boolean available() { return CIOmeroExtension.officialAvailable(); }
    @Override public String buttonLabel() { return "Open OMERO plate…"; }

    @Override public boolean supports(URI plate) {
        try { return OmeroSession.entity(plate).entityType() == EntityType.PLATE; }
        catch (IOException error) { return false; }
    }

    @Override public void choose(Window owner, Consumer<URI> selected) {
        OmeroPlateBrowser.show(owner, selected);
    }

    static void connect(Window owner, Consumer<Client> connected) {
        connect(owner, null, connected);
    }

    static void connect(Window owner, URI address, Consumer<Client> connected) {
        try {
            Consumer<Client> onConnected = client -> {
                remember(client);
                connected.accept(client);
            };
            var form = loginForm(owner, address, onConnected);
            OmeroUi.decorateLogin(form);
            form.show();
        } catch (IOException error) { alert(owner, error); }
    }

    static LoginForm loginForm(Window owner, URI address, Consumer<Client> connected) throws IOException {
        return address == null ? new LoginForm(owner, connected) : new LoginForm(owner, address, null, connected);
    }

    static void remember(Client client) {
        RecentOmeroServers.INSTANCE.remember(client.getApisHandler().getWebServerUri());
    }

    static List<MenuItem> recentItems(Window owner, Consumer<Client> connected) {
        var items = RecentOmeroServers.INSTANCE.addresses().stream().map(address -> {
            var item = new MenuItem(address.toASCIIString(), OmeroUi.icon(OmeroUi.Glyph.SERVER,18));
            item.setOnAction(event -> connect(owner, address, connected));
            return item;
        }).toList();
        if (!items.isEmpty())
            return items;
        var empty = new MenuItem("No recent servers", OmeroUi.icon(OmeroUi.Glyph.SERVER,18));
        empty.setDisable(true);
        return List.of(empty);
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

    @Override public CompletableFuture<BufferedImage> thumbnail(URI image) {
        try { return OmeroThumbnails.get(OmeroSession.connected(image), OmeroSession.entity(image).id()); }
        catch (IOException error) { return CompletableFuture.failedFuture(error); }
    }

    private static void alert(Window owner, Throwable error) {
        var alert = new Alert(Alert.AlertType.ERROR, error.getMessage());
        if (owner != null) alert.initOwner(owner);
        alert.setHeaderText("CI OMERO");
        OmeroUi.decorate(alert, OmeroUi.Glyph.SERVER, OmeroUi.Glyph.CONFIRM);
        alert.show();
    }
}
