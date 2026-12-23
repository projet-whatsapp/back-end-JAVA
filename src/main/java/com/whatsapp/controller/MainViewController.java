

package com.whatsapp.controller;

import com.whatsapp.ui.ChatSession;
import com.whatsapp.ui.Motion;
import com.whatsapp.ui.auth.AuthService;
import com.whatsapp.ui.auth.SocketAuthService;
import javafx.animation.Interpolator;
import javafx.animation.TranslateTransition;

import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;

import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletionException;

public class MainViewController implements AutoCloseable {

    private final javafx.scene.control.Button restoreCall = new javafx.scene.control.Button("Return to call");
    private boolean callActive;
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

        restoreCall.getStyleClass().add("button-primary");
        restoreCall.setMaxWidth(Double.MAX_VALUE);
        restoreCall.setOnAction(e -> navigateFromContent("calls"));
        sidebarController.setNavigationHandler(this::showScreen);

        showScreen("login");
    }

    private void showScreen(String section) {

        if ("settings".equals(section)) {
            if (controllers.get("messages") instanceof MessagesController messages) {
                sidebarController.selectSection("messages");
                showContent(screens.get("messages"));
                messages.showSettings();
            }
            return;
        }
        boolean authScreen =
                "login".equals(section) || "signup".equals(section);

        appShell.setLeft(authScreen ? null : sidebar);

        if (screens.containsKey(section)) {
            showContent(screens.get(section));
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
                welcomeController.setNavigationHandler(this::navigateFromContent);
            }
            if (loadedController instanceof EmptyStateController emptyStateController) {
                emptyStateController.setNavigationHandler(this::navigateFromContent);
            }

            if (loadedController instanceof GroupsController groups) {
                groups.setGroupCall(this::callMember);
                groups.onOpen(id -> {
                    sidebarController.selectSection("messages");
                    showScreen("messages");
                    ((MessagesController) controllers.get("messages")).showConversation(id);
                });
            }
            if (loadedController instanceof MessagesController messages) {
                messages.setGroupCall(this::callMember);
                messages.setGroupManager(chat -> {
                    navigateFromContent("groups");
                    ((GroupsController) controllers.get("groups")).edit(chat);
                });
                messages.setCallHandler((user, type) -> {
                    if (controllers.get("calls") instanceof CallsController calls) {
                        navigateFromContent("calls");
                        calls.startCall(user, type);
                    }
                });
            }

            // CALLS CONTROLLER
            if (loadedController instanceof CallsController callsController) {

                // Appel entrant : amener l'écran Appels au premier plan,
                // même si l'utilisateur est sur Messages.
                callsController.setOnCallScreenRequested(
                        () -> navigateFromContent("calls")
                );

                // Pastille sur le bouton Appels tant qu'un appel est actif.
                callsController.onMinimize(() -> {
                    sidebarController.selectSection("messages");
                    showScreen("messages");
                });
                callsController.setOnCallActiveChanged(active -> {
                    callActive = active;
                    sidebarController.setCallsActive(active);
                    if (!active) appShell.setTop(null);
                });
            }

            // PROFILE CONTROLLER
            if (loadedController instanceof ProfileController profileController) {

                profileController.setOnSignOut(this::signOut);
            }

            showContent(screen);

        } catch (IOException e) {

            throw new IllegalStateException(
                    "Unable to load screen: " + section,
                    e
            );
        }
    }

    private void callMember(com.whatsapp.model.Conversation group, String type) {
        var current = ChatSession.getInstance().getCurrentUser();
        if (current == null) return;
        var members = group.getParticipants().stream().filter(u -> u.getId() != current.getId()).toList();
        if (members.isEmpty()) return;
        var labels = members.stream().map(u -> u.getFullName() + "  @" + u.getUsername()).toList();
        var picker = new javafx.scene.control.ChoiceDialog<>(labels.getFirst(), labels);
        picker.initOwner(appShell.getScene().getWindow());
        picker.setTitle(group.getTitle());
        picker.setHeaderText("Call one member with shared group chat");
        picker.setContentText("Invite");
        picker.showAndWait().ifPresent(label -> {
            navigateFromContent("calls");
            ((CallsController) controllers.get("calls")).startCall(members.get(labels.indexOf(label)), type, group.getId());
        });
    }

    private void navigateFromContent(String target) {
        sidebarController.selectSection(target);
        showScreen(target);
        if ("messages".equals(target)
                && controllers.get("messages") instanceof MessagesController messagesController) {
            messagesController.focusContactInput();
        }
    }

    private void showContent(Node screen) {
        appShell.setTop(callActive && sidebar.getParent() != null && screen != screens.get("calls") ? restoreCall : null);
        contentArea.getChildren().setAll(screen);
        Motion.fadeIn(screen);
        if (!Motion.isReducedMotion()) {
            screen.setTranslateY(6);
            TranslateTransition slide = new TranslateTransition(Duration.millis(200), screen);
            slide.setFromY(6);
            slide.setToY(0);
            slide.setInterpolator(Interpolator.EASE_OUT);
            slide.play();
        }
    }

    private void enterMainApp(com.whatsapp.model.User user) {

        if (user != null) {
            ChatSession.getInstance().setCurrentUser(user);
        }

        sidebarController.selectSection("messages");

        boolean returning = screens.containsKey("messages");
        // Charger le contrôleur des appels dès l'entrée dans l'application.
        // CallsController enregistre ainsi son listener TCP même si l'utilisateur
        // reste dans l'écran Messages lorsqu'un appel entrant arrive.
        showScreen("calls");

        // Revenir immédiatement à l'écran habituel : Messages.
        showScreen("messages");
        if (returning && controllers.get("messages") instanceof MessagesController messages) {
            messages.connect();
        }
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
        sidebarController.close();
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
