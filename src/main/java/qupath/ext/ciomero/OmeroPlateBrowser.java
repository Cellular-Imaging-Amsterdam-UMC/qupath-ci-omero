package qupath.ext.ciomero;

import com.google.gson.JsonObject;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;
import qupath.ext.omero.core.Client;
import qupath.ext.omero.core.apis.webclient.EntityType;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

final class OmeroPlateBrowser {
    private enum Kind { SCREEN, PLATE }
    private record Entry(Kind kind, long id, String name, String group, String owner,
                         String description, String rows, String columns) {}
    private record Inventory(List<Entry> roots, Map<Long, List<Entry>> platesByScreen) {}
    private record Attribute(String label, String value) {}

    private static final String ALL_GROUPS = "All groups";
    private static final String ALL_OWNERS = "All owners";
    private static final Comparator<Entry> BY_NAME = Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparingLong(Entry::id);

    private final Stage stage = new Stage();
    private final Consumer<URI> selected;
    private final ComboBox<Client> server = new ComboBox<>();
    private final ComboBox<String> group = new ComboBox<>();
    private final ComboBox<String> owner = new ComboBox<>();
    private final TextField search = new TextField();
    private final TreeView<Entry> tree = new TreeView<>();
    private final TableView<Attribute> details = new TableView<>();
    private final Label status = new Label();
    private final Label transport = new Label();
    private final Button open = new Button("Open plate", OmeroUi.icon(OmeroUi.Glyph.PLATE, 18));
    private Task<Inventory> loading;
    private Inventory inventory;

    static void show(Window window, Consumer<URI> selected) {
        new OmeroPlateBrowser(window, selected).stage.show();
    }

    private OmeroPlateBrowser(Window window, Consumer<URI> selected) {
        this.selected = selected;
        if (window != null) stage.initOwner(window);
        stage.initModality(Modality.WINDOW_MODAL);
        stage.setTitle("CI OMERO · Plate browser");
        stage.setMinWidth(560);
        stage.setMinHeight(425);
        OmeroUi.decorate(stage);

        server.setId("ci-omero-browser-server");
        server.setAccessibleText("OMERO server");
        server.setMaxWidth(Double.MAX_VALUE);
        server.setConverter(new StringConverter<>() {
            @Override public String toString(Client client) {
                return client == null ? "" : client.getApisHandler().getWebServerUri().toString();
            }
            @Override public Client fromString(String value) { return null; }
        });
        server.setPromptText("Select an OMERO server");
        server.valueProperty().addListener((obs, previous, next) -> load(next));
        Consumer<Client> connected = client -> Platform.runLater(() -> {
            if (stage.isShowing())
                updateConnections(client);
        });
        var connect = new Button("Connect to OMERO…", OmeroUi.icon(OmeroUi.Glyph.CONNECT, 18));
        connect.setOnAction(event -> OmeroPlateProvider.connect(stage, connected));
        var recent = new MenuButton("Recent servers", OmeroUi.icon(OmeroUi.Glyph.SERVER,18));
        recent.setId("ci-omero-browser-recent-servers");
        recent.getItems().setAll(OmeroPlateProvider.recentItems(stage, connected));
        recent.setOnShowing(event -> recent.getItems().setAll(OmeroPlateProvider.recentItems(stage, connected)));
        var connections = new HBox(8, server, connect, recent);
        HBox.setHgrow(server, Priority.ALWAYS);
        var heading = new Label("OMERO screens and plates", OmeroUi.icon(OmeroUi.Glyph.SERVER, 28));
        heading.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");

        search.setId("ci-omero-browser-search");
        search.setPromptText("Filter screens and plates by name");
        group.setAccessibleText("Filter by group");
        owner.setAccessibleText("Filter by owner");
        group.setMaxWidth(Double.MAX_VALUE);
        owner.setMaxWidth(Double.MAX_VALUE);
        group.valueProperty().addListener(obs -> populate());
        owner.valueProperty().addListener(obs -> populate());
        search.textProperty().addListener(obs -> populate());
        var scopes = new HBox(7, group, owner);
        HBox.setHgrow(group, Priority.ALWAYS);
        HBox.setHgrow(owner, Priority.ALWAYS);

        tree.setId("ci-omero-browser-tree");
        tree.setShowRoot(false);
        tree.setCellFactory(view -> new TreeCell<>() {
            @Override protected void updateItem(Entry entry, boolean empty) {
                super.updateItem(entry, empty);
                setText(empty || entry == null ? null : entry.name());
                setGraphic(empty || entry == null ? null : OmeroUi.icon(
                        entry.kind() == Kind.SCREEN ? OmeroUi.Glyph.SERVER : OmeroUi.Glyph.PLATE, 16));
            }
        });
        tree.getSelectionModel().selectedItemProperty().addListener((obs, previous, next) -> showDetails(next));
        tree.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                for (var item = event.getPickResult().getIntersectedNode(); item != null && item != tree; item = item.getParent()) {
                    if (item instanceof TreeCell<?> cell && cell.getTreeItem() == tree.getSelectionModel().getSelectedItem()) {
                        openSelected();
                        break;
                    }
                }
            }
        });
        var selector = new VBox(7, scopes, tree, search);
        VBox.setVgrow(tree, Priority.ALWAYS);
        selector.setMinWidth(230);

        details.setId("ci-omero-browser-details");
        details.setPlaceholder(new Label("Select a screen or plate"));
        var labels = new TableColumn<Attribute, String>("Attribute");
        labels.setCellValueFactory(value -> new ReadOnlyStringWrapper(value.getValue().label()));
        var values = new TableColumn<Attribute, String>("Value");
        values.setCellValueFactory(value -> new ReadOnlyStringWrapper(value.getValue().value()));
        labels.setPrefWidth(135);
        labels.setMaxWidth(180);
        details.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        details.getColumns().setAll(List.of(labels, values));
        var split = new SplitPane(selector, details);
        split.setDividerPositions(.49);

        open.setId("ci-omero-browser-open");
        open.setDefaultButton(true);
        open.setDisable(true);
        open.setOnAction(event -> openSelected());
        var cancel = new Button("Cancel", OmeroUi.icon(OmeroUi.Glyph.CANCEL, 18));
        cancel.setCancelButton(true);
        cancel.setOnAction(event -> stage.close());
        status.setMaxWidth(Double.MAX_VALUE);
        var actions = new HBox(8, status, cancel, open);
        actions.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(status, Priority.ALWAYS);
        var content = new BorderPane(split, new VBox(7, new javafx.scene.layout.HBox(10, heading, CiGuide.help()), connections, transport), null, actions, null);
        content.setPadding(new Insets(12));
        BorderPane.setMargin(split, new Insets(10, 0, 10, 0));
        var screen = ScreenSize.forOwner(window);
        stage.setScene(new Scene(content, Math.min(1080, screen.width()), Math.min(730, screen.height())));
        stage.setOnHidden(event -> stopLoading());
        updateConnections(null);
    }

    private record ScreenSize(double width, double height) {
        static ScreenSize forOwner(Window owner) {
            var screen = owner == null ? javafx.stage.Screen.getPrimary() : javafx.stage.Screen.getScreensForRectangle(
                    owner.getX() + owner.getWidth() / 2, owner.getY() + owner.getHeight() / 2, 1, 1).stream()
                    .findFirst().orElseGet(javafx.stage.Screen::getPrimary);
            var bounds = screen.getVisualBounds();
            return new ScreenSize(bounds.getWidth() - 24, bounds.getHeight() - 48);
        }
    }

    private void updateConnections(Client preferred) {
        server.getItems().setAll(Client.getClients());
        if (preferred != null) server.setValue(preferred);
        else if (!server.getItems().isEmpty()) server.getSelectionModel().selectFirst();
        else load(null);
    }

    private void stopLoading() {
        if (loading != null) loading.cancel();
        loading = null;
    }

    private void load(Client client) {
        stopLoading();
        inventory = null;
        populate();
        transport.setText(client == null ? "Ice · sign in to open plates" : OmeroSession.ice(client).isPresent()
                ? "Ice · raw pixel data" : "Ice unavailable · install OMERO.java and sign in");
        if (client == null) {
            status.setText("Connect to a server to browse its plates.");
            return;
        }
        OmeroPlateProvider.remember(client);
        status.setText("Loading screens and plates…");
        var task = new Task<Inventory>() {
            @Override protected Inventory call() throws IOException { return inventory(client); }
        };
        loading = task;
        task.setOnSucceeded(event -> {
            if (loading != task) return;
            inventory = task.getValue();
            var entries = new ArrayList<>(inventory.roots());
            inventory.platesByScreen().values().forEach(entries::addAll);
            group.getItems().setAll(values(ALL_GROUPS, entries.stream().map(Entry::group).toList()));
            owner.getItems().setAll(values(ALL_OWNERS, entries.stream().map(Entry::owner).toList()));
            group.getSelectionModel().selectFirst();
            owner.getSelectionModel().selectFirst();
            transport.setText(OmeroSession.ice(client).isPresent()
                    ? "Ice · raw pixel data" : "Ice unavailable · install OMERO.java and sign in");
            status.setText(entries.isEmpty() ? "No screens or plates are visible to this account." : "Select a plate to open.");
            populate();
        });
        task.setOnFailed(event -> {
            if (loading != task) return;
            status.setText(task.getException().getMessage());
        });
        Thread.ofVirtual().name("ci-omero-plate-browser").start(task);
    }

    private static List<String> values(String all, Collection<String> names) {
        var list = new ArrayList<String>();
        list.add(all);
        list.addAll(names.stream().filter(name -> !name.isBlank()).distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList());
        return list;
    }

    private void populate() {
        var root = new TreeItem<Entry>();
        if (inventory != null) {
            var query = search.getText().strip().toLowerCase(Locale.ROOT);
            for (var entry : inventory.roots()) {
                var item = new TreeItem<>(entry);
                boolean nameMatches = matches(entry, query);
                for (var plate : inventory.platesByScreen().getOrDefault(entry.id(), List.of())) {
                    if (entry.kind() == Kind.SCREEN && inScope(plate) && (nameMatches || matches(plate, query)))
                        item.getChildren().add(new TreeItem<>(plate));
                }
                item.setExpanded(!query.isBlank() || !item.getChildren().isEmpty() && !inScope(entry));
                if (inScope(entry) && nameMatches || !item.getChildren().isEmpty()) root.getChildren().add(item);
            }
        }
        tree.setRoot(root);
        showDetails(null);
    }

    private boolean inScope(Entry entry) {
        var chosenGroup = group.getValue();
        var chosenOwner = owner.getValue();
        return (chosenGroup == null || chosenGroup.equals(ALL_GROUPS) || chosenGroup.equals(entry.group()))
                && (chosenOwner == null || chosenOwner.equals(ALL_OWNERS) || chosenOwner.equals(entry.owner()));
    }

    private static boolean matches(Entry entry, String query) {
        return entry.name().toLowerCase(Locale.ROOT).contains(query) || Long.toString(entry.id()).contains(query);
    }

    private void showDetails(TreeItem<Entry> item) {
        var entry = item == null ? null : item.getValue();
        open.setDisable(entry == null || entry.kind() != Kind.PLATE || OmeroSession.ice(server.getValue()).isEmpty());
        details.getItems().clear();
        if (entry == null) return;
        var info = details.getItems();
        info.addAll(new Attribute("Name", entry.name()), new Attribute("Type", entry.kind() == Kind.PLATE ? "Plate" : "Screen"),
                new Attribute("OMERO ID", Long.toString(entry.id())), new Attribute("Group", entry.group()), new Attribute("Owner", entry.owner()));
        if (!entry.description().isBlank()) info.add(new Attribute("Description", entry.description()));
        if (entry.kind() == Kind.PLATE) info.addAll(new Attribute("Rows", entry.rows()), new Attribute("Columns", entry.columns()));
        else info.add(new Attribute("Plates", Integer.toString(inventory.platesByScreen().getOrDefault(entry.id(), List.of()).size())));
    }

    private void openSelected() {
        if (open.isDisable()) return;
        var plate = tree.getSelectionModel().getSelectedItem().getValue();
        var uri = OmeroSession.link(server.getValue(), EntityType.PLATE, plate.id());
        stage.close();
        selected.accept(uri);
    }

    private static Inventory inventory(Client client) throws IOException {
        try (var web = new OmeroWeb(client)) {
            var screens = read(web, "api/v0/m/screens/", Kind.SCREEN);
            var plates = read(web, "api/v0/m/plates/", Kind.PLATE);
            var children = new LinkedHashMap<Long, List<Entry>>();
            var linked = new HashSet<Long>();
            for (var screen : screens) {
                var related = read(web, "api/v0/m/screens/" + screen.id() + "/plates/", Kind.PLATE);
                children.put(screen.id(), related);
                related.forEach(plate -> linked.add(plate.id()));
            }
            var roots = new ArrayList<>(screens);
            plates.stream().filter(plate -> !linked.contains(plate.id())).forEach(roots::add);
            return new Inventory(List.copyOf(roots), Map.copyOf(children));
        }
    }

    private static List<Entry> read(OmeroWeb web, String path, Kind kind) throws IOException {
        var entries = new ArrayList<Entry>();
        for (var item : web.collection(path)) {
            var json = item.getAsJsonObject();
            long id = json.get("@id").getAsLong();
            var info = json.getAsJsonObject("omero:details");
            var name = value(json, "Name");
            if (name.isBlank()) name = (kind == Kind.PLATE ? "Plate " : "Screen ") + id;
            entries.add(new Entry(kind, id, name, value(info == null ? null : info.getAsJsonObject("group"), "Name"),
                    value(info == null ? null : info.getAsJsonObject("owner"), "UserName"),
                    value(json, "Description"), value(json, "Rows"), value(json, "Columns")));
        }
        return entries.stream().sorted(BY_NAME).toList();
    }

    private static String value(JsonObject json, String key) {
        var value = json == null ? null : json.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }
}
