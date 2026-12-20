
package com.whatsapp.controller;

import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;

import java.util.Objects;

public class ProfileController implements AutoCloseable {

    @FXML private TextField fullNameField;
    @FXML private TextField usernameField;
    @FXML private TextField phoneNumberField;

    @FXML private Label statusLabel;
    @FXML private Button saveButton;

    @FXML private Label nameLabel;
    @FXML private Label usernameLabel;
    @FXML private Label phoneLabel;
    @FXML private VBox detailsBox;

    private Runnable onSignOut = () -> {};

    private final ChangeListener<User> listener =
            (observable, oldUser, newUser) -> showUser(newUser);

    @FXML
    private void initialize() {
        ChatSession.getInstance()
                .currentUserProperty()
                .addListener(listener);

        showUser(ChatSession.getInstance().getCurrentUser());
    }

    public void setOnSignOut(Runnable onSignOut) {
        this.onSignOut = Objects.requireNonNull(onSignOut);
    }

    @FXML
    private void signOut() {
        onSignOut.run();
    }

    @FXML
    private void saveProfile() {

        User currentUser = ChatSession.getInstance().getCurrentUser();

        if (currentUser == null) {
            showStatus("No user is logged in.", true);
            return;
        }

        String fullName = fullNameField.getText().trim();
        String username = usernameField.getText().trim();
        String phoneNumber = phoneNumberField.getText().trim();

        if (fullName.isEmpty() || username.isEmpty() || phoneNumber.isEmpty()) {
            showStatus("Please fill in all fields.", true);
            return;
        }

        if (!phoneNumber.matches("\\d{10}")) {
            showStatus("Phone number must contain exactly 10 digits.", true);
            return;
        }

        saveButton.setDisable(true);
        showStatus("Updating profile...", false);

        ChatSession.getInstance()
                .getClient()
                .updateProfile(fullName, username, phoneNumber)
                .whenComplete((updatedUser, error) -> Platform.runLater(() -> {

                    saveButton.setDisable(false);

                    if (error != null) {
                        Throwable cause = error.getCause() != null
                                ? error.getCause()
                                : error;

                        showStatus(
                                cause.getMessage() != null
                                        ? cause.getMessage()
                                        : "Unable to update profile.",
                                true
                        );
                        return;
                    }

                    ChatSession.getInstance().setCurrentUser(updatedUser);

                    showStatus("Profile updated successfully!", false);
                }));
    }

    private void showUser(User user) {

        boolean userExists = user != null;

        if (nameLabel != null) {
            nameLabel.setText(userExists
                    ? user.getFullName()
                    : "No user logged in");
        }

        if (usernameLabel != null) {
            usernameLabel.setText(userExists
                    ? "@" + user.getUsername()
                    : "");
            usernameLabel.setVisible(userExists);
            usernameLabel.setManaged(userExists);
        }

        if (phoneLabel != null) {
            phoneLabel.setText(userExists
                    ? user.getPhoneNumber()
                    : "");
        }

        if (detailsBox != null) {
            detailsBox.setVisible(userExists);
            detailsBox.setManaged(userExists);
        }

        if (fullNameField != null) {
            fullNameField.setText(userExists ? user.getFullName() : "");
        }

        if (usernameField != null) {
            usernameField.setText(userExists ? user.getUsername() : "");
        }

        if (phoneNumberField != null) {
            phoneNumberField.setText(userExists ? user.getPhoneNumber() : "");
        }

        if (saveButton != null) {
            saveButton.setDisable(!userExists);
        }

        if (statusLabel != null) {
            statusLabel.setText("");
        }
    }

    private void showStatus(String message, boolean isError) {
        statusLabel.setText(message);

        statusLabel.setStyle(isError
                ? "-fx-text-fill: #d32f2f;"
                : "-fx-text-fill: #2e7d32;");
    }

    @Override
    public void close() {
        ChatSession.getInstance()
                .currentUserProperty()
                .removeListener(listener);
    }
}
