package com.whatsapp.controller;

import javafx.fxml.FXML;

import java.util.Objects;
import java.util.function.Consumer;

public class WelcomeViewController {

    private Consumer<String> navigationHandler = section -> { };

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
}
