package qupath.ext.ciomero;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import qupath.ext.omero.core.Client;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Additional JSON/BIOMERO calls through the current official connection's OMERO session. */
final class OmeroWeb implements AutoCloseable {
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager())
            .connectTimeout(Duration.ofSeconds(10)).build();
    private final URI root;
    private String csrf;

    OmeroWeb(Client client) throws IOException {
        var api = client.getApisHandler();
        root = URI.create(api.getWebServerUri().toASCIIString().replaceAll("/+$", "") + "/");
        var uuid = api.getSessionUuid().orElseThrow(() -> new IOException("Sign in to OMERO first."));
        try {
            var servers = get("api/v0/servers/").getAsJsonArray("data");
            JsonObject choice = null;
            for (var entry : servers) {
                var server = entry.getAsJsonObject();
                if (server.get("host").getAsString().equals(api.getServerAddress())
                        && server.get("port").getAsInt() == api.getServerPort()) { choice = server; break; }
            }
            if (choice == null && servers.size() == 1) choice = servers.get(0).getAsJsonObject();
            if (choice == null) throw new IOException("Could not match the official connection to an OMERO.web server.");
            csrf = get("api/v0/token/").get("data").getAsString();
            post("api/v0/login/", "application/x-www-form-urlencoded", "server=" + choice.get("id").getAsInt()
                    + "&username=" + form(uuid) + "&password=" + form(uuid));
            csrf = get("api/v0/token/").get("data").getAsString();
        } catch (IOException | RuntimeException error) {
            http.close();
            throw error;
        }
    }

    JsonObject get(String path) throws IOException { return send(path, null, null); }
    JsonObject postJson(String path, JsonObject request) throws IOException { return post(path, "application/json", request.toString()); }

    JsonArray collection(String path) throws IOException {
        var all = new JsonArray();
        while (true) {
            var result = get(path + (path.contains("?") ? "&" : "?") + "offset=" + all.size() + "&limit=100");
            var page = result.getAsJsonArray("data");
            all.addAll(page);
            if (page.isEmpty() || !result.has("meta") || all.size() >= result.getAsJsonObject("meta").get("totalCount").getAsInt()) return all;
        }
    }

    URI uri(String path) { return root.resolve(path); }

    private JsonObject post(String path, String contentType, String data) throws IOException { return send(path, contentType, data); }

    private JsonObject send(String path, String contentType, String data) throws IOException {
        var request = HttpRequest.newBuilder(root.resolve(path)).timeout(Duration.ofSeconds(45));
        if (data != null) request.header("Content-Type", contentType).header("Referer", root.toString()).header("X-CSRFToken", csrf)
                .POST(HttpRequest.BodyPublishers.ofString(data));
        try {
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new IOException("OMERO " + path.split("[?]", 2)[0] + " returned HTTP " + response.statusCode());
            return JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("OMERO request interrupted.", error);
        } catch (com.google.gson.JsonParseException | IllegalStateException error) {
            throw new IOException("Expected an OMERO JSON response for " + path.split("[?]", 2)[0], error);
        }
    }

    private static String form(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    @Override public void close() { http.close(); }
}
