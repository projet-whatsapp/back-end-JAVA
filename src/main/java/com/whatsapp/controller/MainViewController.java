
package com.whatsapp.controller;

import com.whatsapp.ui.ChatSession;
import com.whatsapp.ui.auth.AuthService;
import com.whatsapp.ui.auth.SocketAuthService;

import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;

import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletionException;

public class MainViewController implements AutoCloseable {

    private final Map<String, Node> screens = new HashMap<>();
    private final Map<String, AutoCloseable> controllers = new HashMap<>();

    private final AuthService authService = new SocketAuthService();

    @FXML
    private BorderPane appShell;

    @FXML
    private StackPane contentArea;

    @FXML
    private Node sidebar;

    @FXML
    private SidebarController sidebarController;

    @FXML
    private void initialize() {

        sidebarController.setNavigationHandler(this::showScreen);

        showScreen("login");
    }

    private void showScreen(String section) {

        boolean authScreen =
                "login".equals(section) || "signup".equals(section);

        appShell.setLeft(authScreen ? null : sidebar);

        if (screens.containsKey(section)) {
            contentArea.getChildren().setAll(screens.get(section));
            return;
        }

        String resource = switch (section) {

            case "login" ->
                    "/com/whatsapp/view/screens/login-view.fxml";

            case "signup" ->
                    "/com/whatsapp/view/screens/signup-view.fxml";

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

            // LOGIN CONTROLLER
            if (loadedController instanceof LoginController loginController) {

                loginController.setAuthService(authService);

                loginController.setOnShowSignup(
                        () -> showScreen("signup")
                );

                loginController.setOnDevMode(
                        () -> enterMainApp(null)
                );

                loginController.setOnAuthenticated(
                        this::enterMainApp
                );
            }

            // SIGNUP CONTROLLER
            if (loadedController instanceof SignupController signupController) {

                signupController.setAuthService(authService);

                signupController.setOnShowLogin(
                        () -> showScreen("login")
                );

                signupController.setOnRegistered(user -> {

                    showScreen("login");

                    if (controllers.get("login") instanceof LoginController loginController) {

                        loginController.prefillIdentifier(
                                user == null ? "" : user.getUsername()
                        );

                        loginController.showNotice(
                                "Account created! Sign in with your new credentials.",
                                true
                        );
                    }
                });
            }

            // WELCOME CONTROLLER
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

            // PROFILE CONTROLLER
            if (loadedController instanceof ProfileController profileController) {

                profileController.setOnSignOut(this::signOut);
            }

            contentArea.getChildren().setAll(screen);

        } catch (IOException e) {

            throw new IllegalStateException(
                    "Unable to load screen: " + section,
                    e
            );
        }
    }

    private void enterMainApp(com.whatsapp.model.User user) {

        if (user != null) {
            ChatSession.getInstance().setCurrentUser(user);
        }

        sidebarController.selectSection("messages");

        // Charger le contrôleur des appels dès l'entrée dans l'application.
        // CallsController enregistre ainsi son listener TCP même si l'utilisateur
        // reste dans l'écran Messages lorsqu'un appel entrant arrive.
        showScreen("calls");

        // Revenir immédiatement à l'écran habituel : Messages.
        showScreen("messages");
    }

    // =========================================================
    // SIGN OUT
    // =========================================================

    private void signOut() {

        ChatSession session = ChatSession.getInstance();

        // If the server is already disconnected,
        // clean up the local session.
        if (!session.getClient().isConnected()) {

            session.setCurrentUser(null);

            showScreen("login");

            return;
        }

        // Ask the server to disconnect the user.
        session.getClient().logout().whenComplete((ignored, error) ->

                Platform.runLater(() -> {

                    if (error != null) {

                        Throwable cause = error;

                        while (cause instanceof CompletionException
                                && cause.getCause() != null) {

                            cause = cause.getCause();
                        }

                        Alert alert = new Alert(Alert.AlertType.ERROR);

                        alert.setTitle("Logout error");

                        alert.setHeaderText("Unable to sign out");

                        alert.setContentText(
                                cause.getMessage() == null
                                        ? "An error occurred while signing out."
                                        : cause.getMessage()
                        );

                        alert.showAndWait();

                        return;
                    }

                    // Server logout succeeded.
                    session.setCurrentUser(null);

                    showScreen("login");
                })
        );
    }

    @Override
    public void close() {

        controllers.values().forEach(controller -> {

            try {
                controller.close();

            } catch (Exception e) {

                System.err.println(
                        "Unable to close screen: " + e.getMessage()
                );
            }
        });

        controllers.clear();

        screens.clear();
    }
}
