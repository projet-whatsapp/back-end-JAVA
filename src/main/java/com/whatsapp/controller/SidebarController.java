
package com.whatsapp.controller;

import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Circle;

import java.net.URL;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

public class SidebarController {

    @FXML
    private Button homeButton;

    @FXML
    private Button messagesButton;

    @FXML
    private Button callsButton;

    @FXML
    private Button groupsButton;

    @FXML
    private Button profileButton;

    @FXML
    private StackPane avatarContainer;

    private Consumer<String> navigationHandler = section -> {};

    @FXML
    private void initialize() {

        setActive(messagesButton);

        loadProfileImage();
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

        List<Button> buttons = List.of(
                homeButton,
                messagesButton,
                callsButton,
                groupsButton,
                profileButton
        );

        for (Button button : buttons) {
            button.getStyleClass().remove("active");
        }

        selected.getStyleClass().add("active");
    }

    private void loadProfileImage() {

        URL imageUrl = getClass().getResource(
                "/com/whatsapp/view/images/profile.png"
        );

        // Keep the default avatar when no picture exists.
        if (imageUrl == null) {
            return;
        }

        Image image = new Image(imageUrl.toExternalForm());

        ImageView imageView = new ImageView(image);

        imageView.setFitWidth(42);
        imageView.setFitHeight(42);
        imageView.setPreserveRatio(false);
        imageView.setSmooth(true);

        imageView.setClip(new Circle(21, 21, 21));

        avatarContainer.getChildren().setAll(imageView);
    }
}
