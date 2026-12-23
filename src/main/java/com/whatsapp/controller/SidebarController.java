
package com.whatsapp.controller;

import com.whatsapp.model.User;
import com.whatsapp.ui.Avatars;
import com.whatsapp.ui.ChatSession;
import javafx.beans.value.ChangeListener;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Circle;
import org.kordamp.ikonli.javafx.FontIcon;

import java.net.URL;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

public class SidebarController implements AutoCloseable {

    @FXML private Button homeButton;
    @FXML private Button messagesButton;
    @FXML private Button callsButton;
    @FXML private Button groupsButton;
    @FXML private Button profileButton;

    @FXML private void showSettings() {
        navigationHandler.accept("settings");
    }
    @FXML private StackPane avatarContainer;
    @FXML private FontIcon avatarFallback;

    private Consumer<String> navigationHandler = section -> { };

    private final ChangeListener<User> userListener = (observable, oldUser, newUser) -> renderAvatar(newUser);

    @FXML
    private void initialize() {
        com.whatsapp.ui.Motion.pressFeedback(homeButton, messagesButton, callsButton, groupsButton, profileButton);
        setActive(homeButton);
        ChatSession.getInstance().currentUserProperty().addListener(userListener);
        renderAvatar(ChatSession.getInstance().getCurrentUser());
    }

    public void setNavigationHandler(Consumer<String> handler) {
        this.navigationHandler = Objects.requireNonNull(handler);
    }

    public void selectSection(String section) {
        switch (section) {
            case "welcome" -> setActive(homeButton);
            case "messages" -> setActive(messagesButton);
            case "calls" -> setActive(callsButton);
            case "groups" -> setActive(groupsButton);
            case "profile" -> setActive(profileButton);
            default -> { }
        }
    }

    /** Met en évidence le bouton Appels tant qu'un appel est en cours. */
    public void setCallsActive(boolean active) {
        callsButton.getStyleClass().remove("has-active-call");
        if (active) {
            callsButton.getStyleClass().add("has-active-call");
        }
    }

    @FXML
    private void showHome() {
        navigate("welcome", homeButton);
    }

    @FXML
    private void showMessages() {
        navigate("messages", messagesButton);
    }

    @FXML
    private void showCalls() {
        navigate("calls", callsButton);
    }

    @FXML
    private void showGroups() {
        navigate("groups", groupsButton);
    }

    @FXML
    private void showProfile() {
        navigate("profile", profileButton);
    }

    private void navigate(String section, Button selected) {
        setActive(selected);
        navigationHandler.accept(section);
    }

    private void setActive(Button selected) {
        List<Button> buttons = List.of(homeButton, messagesButton, callsButton, groupsButton, profileButton);
        for (Button button : buttons) {
            button.getStyleClass().remove("active");
            button.setAccessibleText(button.getAccessibleText().replace(" (selected)", ""));
        }
        selected.getStyleClass().add("active");
        selected.setAccessibleText(selected.getAccessibleText() + " (selected)");
    }

    private void renderAvatar(User user) {
        avatarContainer.getChildren().removeIf(node -> node.getStyleClass().contains("avatar-initials")
                || node instanceof ImageView);

        if (user == null) {
            avatarFallback.setVisible(true);
            return;
        }

        URL imageUrl = getClass().getResource("/com/whatsapp/view/images/profile.png");
        if (imageUrl != null) {
            ImageView imageView = new ImageView(new Image(imageUrl.toExternalForm(), 40, 40, false, true));
            imageView.setClip(new Circle(20, 20, 20));
            avatarContainer.getChildren().setAll(imageView);
            avatarFallback.setVisible(false);
            return;
        }

        Label initials = new Label(Avatars.initialsOf(user.getFullName()));
        initials.getStyleClass().add("avatar-initials");
        avatarContainer.getChildren().setAll(initials);
        avatarFallback.setVisible(false);
        profileButton.setAccessibleText("Profile (" + user.getFullName() + ")");
    }

    @Override
    public void close() {
        ChatSession.getInstance().currentUserProperty().removeListener(userListener);
    }
}
