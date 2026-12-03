package qupath.ext.ciomero;

import qupath.ext.omero.core.Client;
import qupath.ext.omero.core.apis.ApisHandler;
import qupath.ext.omero.core.apis.webclient.EntityType;
import qupath.ext.omero.core.apis.webclient.SimpleServerEntity;
import qupath.ext.omero.core.imageserver.OmeroImageServer;
import qupath.ext.omero.core.pixelapis.ice.IceApi;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class OmeroSession {
    static URI server(URI value) throws IOException {
        if (!Set.of("http", "https").contains(value.getScheme()) || value.getHost() == null
                || value.getUserInfo() != null || value.getFragment() != null)
            throw new IOException("Enter an OMERO HTTP(S) link without credentials.");
        try { return Client.getServerURI(value); }
        catch (java.net.URISyntaxException error) { throw new IOException("Invalid OMERO server URI.", error); }
    }

    static SimpleServerEntity entity(URI uri) throws IOException {
        server(uri);
        return ApisHandler.parseEntity(uri).orElseThrow(() -> new IOException("Use a link to an OMERO plate, dataset or image."));
    }

    static Client connected(URI uri) throws IOException {
        return Client.getClientFromURI(server(uri)).orElseThrow(() ->
                new IOException("Connect to " + uri.getHost() + " using Extensions → OMERO → Browse server first."));
    }

    static URI link(Client client, EntityType type, long id) {
        return URI.create(client.getApisHandler().getEntityUri(new SimpleServerEntity(type, id)));
    }

    static OmeroImageServer image(URI uri) throws IOException {
        var client = connected(uri);
        var ice = ice(client);
        if (ice.isEmpty()) throw new IOException("OMERO Ice is unavailable. Install the OMERO.java dependencies and sign in.");
        try { return new OmeroImageServer(uri, client, ice.get(), List.of()); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException("OMERO read interrupted.", error); }
        catch (Exception error) { throw new IOException("Could not read OMERO image " + entity(uri).id(), error); }
    }

    static java.util.Optional<IceApi> ice(Client client) {
        return client == null ? java.util.Optional.empty() : client.getAvailablePixelAPIs().stream()
                .filter(IceApi.class::isInstance).map(IceApi.class::cast).findFirst();
    }

    static <T> T get(java.util.concurrent.CompletableFuture<T> task) throws IOException {
        try { return task.get(60, TimeUnit.SECONDS); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException("OMERO request interrupted.", error); }
        catch (Exception error) { throw new IOException("OMERO request failed.", error.getCause() == null ? error : error.getCause()); }
    }

    private OmeroSession() {}
}
