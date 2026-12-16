package qupath.ext.ciomero;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import qupath.lib.common.Version;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.extensions.QuPathExtension;

public final class CIOmeroExtension implements QuPathExtension {
    static boolean officialAvailable() {
        try {
            Class.forName("qupath.ext.omero.core.Client", false, CIOmeroExtension.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError error) { return false; }
    }

    @Override public void installExtension(QuPathGUI gui) {
        if (!officialAvailable()) return;
        var menu = gui.getMenu("Extensions>CI OMERO", true);
        menu.setGraphic(OmeroUi.icon(OmeroUi.Glyph.SERVER, 18));
        var connect = new MenuItem("Connect to OMERO…", OmeroUi.icon(OmeroUi.Glyph.CONNECT, 18));
        connect.setOnAction(event -> OmeroPlateProvider.connect(gui.getStage(), client -> {}));
        var recent = new Menu("Recent servers", OmeroUi.icon(OmeroUi.Glyph.SERVER,18));
        recent.getItems().setAll(OmeroPlateProvider.recentItems(gui.getStage(), client -> {}));
        recent.setOnShowing(event -> recent.getItems().setAll(OmeroPlateProvider.recentItems(gui.getStage(), client -> {})));
        menu.getItems().addAll(connect, recent);
        CiGuide.install(gui, menu);
    }

    @Override public String getName() { return "CI OMERO"; }
    @Override public String getDescription() { return "OMERO plates and workflow result publishing for QuPath."; }
    @Override public Version getQuPathVersion() { return Version.parse("0.7.0"); }
}
