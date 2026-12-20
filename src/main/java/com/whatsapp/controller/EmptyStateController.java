package com.whatsapp.controller;

import javafx.fxml.FXML;

import java.util.Objects;
import java.util.function.Consumer;

public class EmptyStateController {

    private Consumer<String> navigationHandler = section -> { };

    public void setNavigationHandler(Consumer<String> handler) {
        this.navigationHandler = Objects.requireNonNull(handler);
    }

    @FXML
    private void backToMessages() {
        navigationHandler.accept("messages");
    }
}
