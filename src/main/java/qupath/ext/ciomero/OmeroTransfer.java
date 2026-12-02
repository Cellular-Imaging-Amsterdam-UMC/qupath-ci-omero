package qupath.ext.ciomero;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import omero.gateway.Gateway;
import omero.gateway.LoginCredentials;
import omero.gateway.SecurityContext;
import omero.gateway.facility.BrowseFacility;
import omero.gateway.facility.DataManagerFacility;
import omero.gateway.model.DataObject;
import omero.log.SimpleLogger;
import qupath.ext.omero.core.Client;
import qupath.ext.omero.core.apis.commonentities.shapes.ShapeCreator;
import qupath.ext.omero.core.apis.webclient.EntityType;
import qupath.ext.omero.core.apis.webclient.SimpleServerEntity;
import qupath.lib.objects.PathObject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class OmeroTransfer implements AutoCloseable {
    record Destination(DataObject object, SecurityContext context, String group, boolean canAnnotate, boolean canLink) {}
    private final Gateway gateway = new Gateway(new SimpleLogger());
    private final Client client;
    private final BrowseFacility browse;
    private final DataManagerFacility data;

    OmeroTransfer(Client client) throws Exception {
        this.client = client;
        var api = client.getApisHandler();
        var id = api.getSessionUuid().orElseThrow(() -> new IOException("Sign in to OMERO before publishing."));
        var ice = client.getPixelAPI(qupath.ext.omero.core.pixelapis.ice.IceApi.class);
        var configuredHost = ice.getServerAddress().get();
        var hostname = configuredHost == null || configuredHost.isBlank() ? api.getWebServerUri().getHost() : configuredHost;
        var port = ice.getServerPort().get() > 0 ? ice.getServerPort().get() : api.getServerPort();
        try {
            gateway.connect(new LoginCredentials(id, id, hostname, port));
            browse = gateway.getFacility(BrowseFacility.class);
            data = gateway.getFacility(DataManagerFacility.class);
        } catch (Exception error) { gateway.close(); throw error; }
    }

    Destination destination(SimpleServerEntity entity) throws Exception {
        String kind = switch (entity.entityType()) {
            case PLATE -> "plates";
            case DATASET -> "datasets";
            default -> throw new IOException("Choose an OMERO plate or dataset for result files.");
        };
        JsonObject details;
        try (var web = new OmeroWeb(client)) {
            details = web.get("api/v0/m/" + kind + "/" + entity.id() + "/").getAsJsonObject("data").getAsJsonObject("omero:details");
        }
        var group = details.getAsJsonObject("group");
        var permissions = details.getAsJsonObject("permissions");
        var context = new SecurityContext(group.get("@id").getAsLong());
        DataObject object = switch (entity.entityType()) {
            case PLATE -> browse.getPlates(context, List.of(entity.id())).stream().findFirst().orElse(null);
            case DATASET -> browse.getDatasets(context, List.of(entity.id())).stream().findFirst().orElse(null);
            default -> throw new IOException("Choose an OMERO plate or dataset for result files.");
        };
        if (object == null) throw new IOException("OMERO target " + entity.id() + " is not accessible.");
        return new Destination(object, context, group.get("Name").getAsString(),
                permissions.get("canAnnotate").getAsBoolean(), permissions.get("canLink").getAsBoolean());
    }

    long attach(Destination target, Path file, String mime, String workflow) throws Exception {
        if (!target.canAnnotate()) throw new IOException("The OMERO account cannot attach files to the destination.");
        var annotation = data.attachFile(target.context(), file.toFile(), mime, "CI Workflow " + workflow,
                "nl.amsterdamumc.qupath.ci-workflow", target.object()).get(90, TimeUnit.SECONDS);
        if (annotation == null || annotation.getId() <= 0) throw new IOException("OMERO did not confirm the attachment.");
        return annotation.getId();
    }

    void submitZarr(List<String> sharedPaths, SimpleServerEntity dataset) throws Exception {
        if (dataset.entityType() != EntityType.DATASET) throw new IOException("Choose an OMERO dataset for derived OME-Zarr images.");
        var destination = destination(dataset);
        if (!destination.canLink()) throw new IOException("The OMERO account cannot add images to the destination dataset.");
        var upload = new JsonObject();
        var local = new JsonArray();
        sharedPaths.forEach(local::add);
        upload.add("selectedLocal", local);
        var selection = new JsonArray();
        selection.add("Dataset");
        selection.add(dataset.id());
        var targets = new JsonArray();
        targets.add(selection);
        upload.add("selectedOmero", targets);
        upload.addProperty("group", destination.group());
        var request = new JsonObject();
        request.add("upload", upload);
        try (var web = new OmeroWeb(client)) {
            var response = web.postJson("omero_biomero/api/importer/import_selected/", request);
            if (!response.has("status") || !"success".equals(response.get("status").getAsString()))
                throw new IOException("BIOMERO did not confirm the OME-Zarr import submission.");
        }
    }

    int sendRois(long imageId, List<? extends PathObject> objects, BooleanSupplier cancelled) throws Exception {
        int sent = 0;
        var batch = new ArrayList<qupath.ext.omero.core.apis.commonentities.shapes.Shape>();
        for (var object : objects) {
            WorkflowOmeroResults.check(cancelled);
            if (!object.hasROI()) continue;
            var shapes = ShapeCreator.createShapes(object, false);
            if (shapes.isEmpty()) continue;
            batch.addAll(shapes);
            if (batch.size() >= 250) {
                OmeroSession.get(client.getApisHandler().addShapes(imageId, batch));
                sent += batch.size();
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            OmeroSession.get(client.getApisHandler().addShapes(imageId, batch));
            sent += batch.size();
        }
        return sent;
    }

    @Override public void close() throws Exception { gateway.close(); }
}
