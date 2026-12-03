package qupath.ext.ciomero;

import javafx.beans.property.StringProperty;
import qupath.lib.gui.prefs.PathPrefs;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

final class RecentOmeroServers {
    private static final int LIMIT = 5;
    static final RecentOmeroServers INSTANCE = new RecentOmeroServers(
            PathPrefs.createPersistentPreference("ciOmeroRecentServers", ""));
    private final StringProperty preference;

    RecentOmeroServers(StringProperty preference) {
        this.preference = preference;
    }

    List<URI> addresses() {
        return preference.get().lines().map(RecentOmeroServers::parse)
                .filter(Objects::nonNull).distinct().limit(LIMIT).toList();
    }

    void remember(URI uri) {
        var address = publicAddress(uri);
        if (address == null)
            return;
        var addresses = new ArrayList<>(addresses());
        addresses.remove(address);
        addresses.addFirst(address);
        var value = String.join("\n", addresses.stream().limit(LIMIT).map(URI::toASCIIString).toList());
        if (!value.equals(preference.get()))
            preference.set(value);
    }

    private static URI parse(String value) {
        try {
            return publicAddress(URI.create(value));
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static URI publicAddress(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null)
            return null;
        var scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http"))
            return null;
        int port = uri.getPort();
        if (port == (scheme.equals("https") ? 443 : 80))
            port = -1;
        try {
            var origin = new URI(scheme, null, uri.getHost().toLowerCase(Locale.ROOT), port, null, null, null);
            var path = uri.normalize().getRawPath().replaceFirst("/+$", "");
            return URI.create(origin.toASCIIString() + path);
        } catch (IllegalArgumentException | URISyntaxException error) {
            return null;
        }
    }
}
