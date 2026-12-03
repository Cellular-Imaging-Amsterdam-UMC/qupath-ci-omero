package qupath.ext.ciomero;

import qupath.ext.omero.core.Client;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

final class OmeroThumbnails {
    private static final int SIZE = 96;
    private static final int CACHE_SIZE = 1200;
    private static final long CACHE_TIME = Duration.ofMinutes(15).toNanos();
    private static final Executor REQUESTS = Executors.newFixedThreadPool(6, Thread.ofVirtual().name("ci-omero-thumb-", 0).factory());
    private static final Map<Client, SessionCache> SESSIONS = new IdentityHashMap<>();

    private record Entry(BufferedImage image, long expires) {}

    static CompletableFuture<BufferedImage> get(Client client, long image) {
        var active = Client.getClients();
        SessionCache cache;
        synchronized (SESSIONS) {
            SESSIONS.keySet().removeIf(key -> active.stream().noneMatch(member -> member == key));
            cache = SESSIONS.computeIfAbsent(client, key -> new SessionCache());
        }
        return cache.get(client, image);
    }

    private static final class SessionCache {
        private final LinkedHashMap<Long, Entry> thumbnails = new LinkedHashMap<>(16, .75f, true);
        private final Map<Long, CompletableFuture<BufferedImage>> inFlight = new HashMap<>();

        synchronized CompletableFuture<BufferedImage> get(Client client, long image) {
            var cached = thumbnails.get(image);
            if (cached != null && System.nanoTime() < cached.expires())
                return CompletableFuture.completedFuture(cached.image());
            thumbnails.remove(image);
            var pending = inFlight.get(image);
            if (pending != null) return pending;
            var future = new CompletableFuture<BufferedImage>();
            inFlight.put(image, future);
            REQUESTS.execute(() -> load(client, image, future));
            return future;
        }

        private void load(Client client, long image, CompletableFuture<BufferedImage> future) {
            try {
                if (Client.getClients().stream().noneMatch(member -> member == client))
                    throw new IOException("The OMERO session was closed.");
                var thumbnail = OmeroSession.get(client.getApisHandler().getThumbnail(image, SIZE));
                if (thumbnail == null) throw new IOException("OMERO returned no thumbnail for image " + image + ".");
                synchronized (this) {
                    thumbnails.put(image, new Entry(thumbnail, System.nanoTime() + CACHE_TIME));
                    while (thumbnails.size() > CACHE_SIZE) thumbnails.pollFirstEntry();
                    inFlight.remove(image);
                }
                future.complete(thumbnail);
            } catch (Exception error) {
                synchronized (this) { inFlight.remove(image); }
                future.completeExceptionally(error);
            }
        }
    }

    private OmeroThumbnails() {}
}
