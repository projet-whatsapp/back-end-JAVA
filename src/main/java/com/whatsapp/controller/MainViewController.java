
package com.whatsapp.controller;

import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.layout.StackPane;

import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

public class MainViewController implements AutoCloseable {

    private final Map<String, Node> screens = new HashMap<>();
    private final Map<String, AutoCloseable> controllers = new HashMap<>();

    @FXML
    private StackPane contentArea;

    @FXML
    private SidebarController sidebarController;

    @FXML
    private void initialize() {

        sidebarController.setNavigationHandler(this::showScreen);

        showScreen("messages");
    }

    private void showScreen(String section) {

        if (screens.containsKey(section)) {
            contentArea.getChildren().setAll(screens.get(section));
            return;
        }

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

            FXMLLoader loader = new FXMLLoader(url);
            Node screen = loader.load();
            screens.put(section, screen);
            Object loadedController = loader.getController();
            if (loadedController instanceof AutoCloseable controller) {
                controllers.put(section, controller);
            }
            if (loadedController instanceof WelcomeViewController welcomeController) {
                welcomeController.setNavigationHandler(target -> {
                    sidebarController.selectSection(target);
                    showScreen(target);
                    if ("messages".equals(target)
                            && controllers.get("messages") instanceof MessagesController messagesController) {
                        messagesController.focusContactInput();
                    }
                });
            }

            contentArea.getChildren().setAll(screen);

        } catch (IOException e) {

            throw new IllegalStateException(
                    "Unable to load screen: " + section, e
            );
        }
    }

    @Override
    public void close() {
        controllers.values().forEach(controller -> {
            try {
                controller.close();
            } catch (Exception e) {
                System.err.println("Unable to close screen: " + e.getMessage());
            }
        });
        controllers.clear();
        screens.clear();
    }
}
