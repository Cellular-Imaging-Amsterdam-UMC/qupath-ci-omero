package qupath.ext.ciomero;

import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import qupath.ext.omero.gui.login.LoginForm;

final class OmeroUi {
    enum Glyph { SERVER, CONNECT, PLATE, CONFIRM, SAVE, CANCEL }

    private static Image windowIcon;

    static Canvas icon(Glyph glyph, int size) {
        var icon = new Canvas(size, size);
        icon.setMouseTransparent(true);
        var g = icon.getGraphicsContext2D();
        g.scale(size / 18.0, size / 18.0);
        g.setFill(Color.web("#176d64"));
        g.fillRoundRect(0, 0, 18, 18, 6, 6);
        g.setStroke(Color.web("#cbf5df"));
        g.setFill(Color.web("#cbf5df"));
        g.setLineWidth(1.35);
        switch (glyph) {
            case SERVER -> {
                g.strokeRoundRect(4, 4, 10, 4, 1, 1);
                g.strokeRoundRect(4, 10, 10, 4, 1, 1);
                g.fillOval(6, 5.4, 1.2, 1.2);
                g.fillOval(6, 11.4, 1.2, 1.2);
            }
            case CONNECT -> {
                g.strokeRoundRect(4, 9, 5.5, 4, 2, 2);
                g.strokeRoundRect(8.5, 5, 5.5, 4, 2, 2);
                g.strokeLine(7.5, 10.5, 10.5, 7.5);
            }
            case PLATE -> {
                g.strokeRoundRect(3.5, 4.5, 11, 9, 2, 2);
                for (int y : new int[]{7, 10})
                    for (double x : new double[]{6, 8.5, 11}) g.fillOval(x, y, 1.25, 1.25);
            }
            case CONFIRM -> {
                g.strokeLine(4.5, 9, 7.5, 12);
                g.strokeLine(7.5, 12, 13.5, 6);
            }
            case SAVE -> {
                g.strokeRoundRect(4, 4, 10, 10, 1.5, 1.5);
                g.strokeLine(7, 4, 7, 7);
                g.strokeLine(7, 7, 11, 7);
                g.strokeRoundRect(7, 10, 4, 4, 1, 1);
            }
            case CANCEL -> {
                g.strokeOval(4, 4, 10, 10);
                g.strokeLine(7, 7, 11, 11);
                g.strokeLine(11, 7, 7, 11);
            }
        }
        return icon;
    }

    static void decorate(Dialog<?> dialog, Glyph heading, Glyph confirm) {
        dialog.setGraphic(icon(heading, 28));
        var pane = dialog.getDialogPane();
        for (var type : pane.getButtonTypes()) {
            if (pane.lookupButton(type) instanceof Button button)
                button.setGraphic(icon(type.getButtonData().isCancelButton() ? Glyph.CANCEL : confirm, 18));
        }
        if (pane.getScene().getWindow() instanceof Stage stage) decorate(stage);
    }

    static void decorateLogin(LoginForm form) {
        var scene = form.getScene();
        var cancel = new Button("Cancel", icon(Glyph.CANCEL, 18));
        cancel.setCancelButton(true);
        cancel.setOnAction(event -> form.close());

        var buttons = new HBox(8, cancel);
        buttons.setAlignment(Pos.CENTER);
        var root = scene.getRoot();
        if (root instanceof VBox box) {
            box.getChildren().stream().filter(Label.class::isInstance).map(Label.class::cast).findFirst()
                    .ifPresent(label -> label.setGraphic(icon(Glyph.SERVER, 28)));
            var connect = box.getChildren().stream().filter(Button.class::isInstance).map(Button.class::cast)
                    .findFirst().orElse(null);
            if (connect != null) {
                connect.setGraphic(icon(Glyph.CONNECT, 18));
                box.getChildren().remove(connect);
                buttons.getChildren().add(connect);
            }
            box.getChildren().add(buttons);
        } else {
            var container = new BorderPane();
            scene.setRoot(container);
            container.setCenter(root);
            container.setBottom(buttons);
            BorderPane.setMargin(buttons, new Insets(8));
        }

        // The official login form handles Enter for sign-in at the scene level.
        form.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER && cancel.isFocused()) {
                event.consume();
                cancel.fire();
            }
        });
        decorate(form);
        // The official extension owns the wait and sign-in error windows of this form.
        ListChangeListener<Window> children = change -> {
            while (change.next()) {
                for (var window : change.getAddedSubList()) {
                    if (window instanceof Stage stage && stage.getOwner() == form) decorate(stage);
                }
            }
        };
        form.addEventHandler(WindowEvent.WINDOW_SHOWING, event -> Window.getWindows().addListener(children));
        form.addEventHandler(WindowEvent.WINDOW_HIDDEN, event -> Window.getWindows().removeListener(children));
    }

    static void decorate(Stage stage) {
        if (windowIcon == null) {
            var parameters = new SnapshotParameters();
            parameters.setFill(Color.TRANSPARENT);
            windowIcon = icon(Glyph.SERVER, 48).snapshot(parameters, null);
        }
        stage.getIcons().setAll(windowIcon);
    }

    private OmeroUi() {}
}
