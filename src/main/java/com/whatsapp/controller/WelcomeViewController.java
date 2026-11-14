
package com.whatsapp.controller;

import javafx.fxml.FXML;
import javafx.scene.control.Alert;
import javafx.scene.control.TextInputDialog;

import java.util.Optional;

public class WelcomeViewController {

    @FXML
    private void handleAddContact() {
        showInputDialog(
                "Add Contact",
                "Enter the contact's name:"
        );
    }

    @FXML
    private void handleCreateGroup() {
        showInputDialog(
                "Create Group",
                "Enter the group name:"
        );
    }

    private void showInputDialog(String title, String message) {

        TextInputDialog dialog = new TextInputDialog();

        dialog.setTitle(title);
        dialog.setHeaderText(null);
        dialog.setContentText(message);

        Optional<String> result = dialog.showAndWait();

        result.filter(name -> !name.trim().isEmpty())
                .ifPresent(name -> {
                    Alert alert = new Alert(Alert.AlertType.INFORMATION);
                    alert.setTitle(title);
                    alert.setHeaderText(null);
                    alert.setContentText(
                            title + ": " + name
                    );
                    alert.showAndWait();
                });
    }
}
