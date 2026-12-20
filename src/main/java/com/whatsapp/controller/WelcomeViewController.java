package com.whatsapp.controller;

import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;
import javafx.fxml.FXML;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;

import java.util.Objects;
import java.util.function.Consumer;

public class WelcomeViewController {

    @FXML private ScrollPane scrollPane;
    @FXML private VBox scrollContent;
    @FXML private Label sessionGreeting;

    private Consumer<String> navigationHandler = section -> { };

    @FXML
    private void initialize() {
        scrollPane.viewportBoundsProperty().addListener((o, old, bounds) ->
                scrollContent.setMinHeight(bounds.getHeight()));

        User user = ChatSession.getInstance().getCurrentUser();
        if (user != null) {
            sessionGreeting.setText("Signed in as @" + user.getUsername()
                    + ". Start a direct conversation, find contacts by username or phone, and pick up where you left off.");
        }
    }

    public void setNavigationHandler(Consumer<String> handler) {
        this.navigationHandler = Objects.requireNonNull(handler);
    }

    @FXML
    private void handleAddContact() {
        navigationHandler.accept("messages");
    }

    @FXML
    private void handleCreateGroup() {
        navigationHandler.accept("groups");
    }

    @FXML
    private void handleViewCalls() {
        navigationHandler.accept("calls");
    }
}
