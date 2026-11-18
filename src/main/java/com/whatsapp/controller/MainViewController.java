
package com.whatsapp.controller;

import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.layout.StackPane;

import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

public class MainViewController {

    private final Map<String, Node> screens = new HashMap<>();
    private MessagesViewController messagesController;

    @FXML
    private StackPane contentArea;

    @FXML
    private SidebarController sidebarController;

    @FXML
    private void initialize() {

        sidebarController.setNavigationHandler(this::showScreen);

        // Display welcome screen when application starts
        showScreen("welcome");
    }

    private void showScreen(String section) {

        String resource = switch (section) {

            case "welcome" ->
                    "/com/whatsapp/view/screens/welcome-view.fxml";

            case "messages" ->
                    "/com/whatsapp/view/screens/messages-view.fxml";

            case "calls" ->
                    "/com/whatsapp/view/screens/calls-view.fxml";

            case "groups" ->
                    "/com/whatsapp/view/screens/groups-view.fxml";

            case "profile" ->
                    "/com/whatsapp/view/screens/profile-view.fxml";

            default ->
                    "/com/whatsapp/view/screens/welcome-view.fxml";
        };

        try {

            URL url = MainViewController.class.getResource(resource);

            if (url == null) {
                throw new IllegalStateException(
                        "View not found: " + resource
                );
            }

            Node screen = screens.get(resource);
            if (screen == null) {
                FXMLLoader loader = new FXMLLoader(url);
                screen = loader.load();
                screens.put(resource, screen);
                if (loader.getController() instanceof MessagesViewController controller) {
                    messagesController = controller;
                }
            }

            contentArea.getChildren().setAll(screen);

        } catch (IOException e) {

            throw new IllegalStateException(
                    "Unable to load screen: " + section, e
            );
        }
    }

    public void dispose() {
        if (messagesController != null) {
            messagesController.dispose();
        }
    }
}
