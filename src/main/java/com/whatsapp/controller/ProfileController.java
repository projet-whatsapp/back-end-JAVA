package com.whatsapp.controller;

import com.whatsapp.model.User;
import com.whatsapp.ui.Avatars;
import com.whatsapp.ui.ChatSession;
import com.whatsapp.ui.FeedbackBanner;
import com.whatsapp.util.PhoneValidator;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.javafx.FontIcon;

import java.util.Objects;
import java.util.regex.Pattern;

public class ProfileController implements AutoCloseable {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_]{3,50}$");

    @FXML private ScrollPane scrollPane;
    @FXML private VBox scrollContent;
    @FXML private StackPane profileAvatar;
    @FXML private FontIcon avatarFallbackIcon;
    @FXML private TextField fullNameField;
    @FXML private TextField usernameField;
    @FXML private TextField phoneNumberField;

    @FXML private HBox statusBox;
    @FXML private FontIcon statusIcon;
    @FXML private Label statusLabel;
    @FXML private Button saveButton;
    @FXML private Button signOutButton;

    @FXML private Label nameLabel;
    @FXML private Label usernameLabel;
    @FXML private Label fullNameError;
    @FXML private Label usernameError;
    @FXML private Label phoneError;

    private Runnable onSignOut = () -> { };
    private boolean saving;

    private final ChangeListener<User> listener =
            (observable, oldUser, newUser) -> showUser(newUser);

    @FXML
    private void initialize() {
        scrollPane.viewportBoundsProperty().addListener((o, old, bounds) ->
                scrollContent.setMinHeight(bounds.getHeight()));

        bindClearOnType(fullNameField, fullNameError);
        bindClearOnType(usernameField, usernameError);
        bindClearOnType(phoneNumberField, phoneError);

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
        if (saving) return;

        User currentUser = ChatSession.getInstance().getCurrentUser();
        if (currentUser == null) {
            showStatus("No user is logged in.", FeedbackBanner.Type.ERROR);
            return;
        }

        String fullName = fullNameField.getText().trim();
        String username = usernameField.getText().trim();
        String phoneNumber = phoneNumberField.getText().trim();

        TextField firstInvalid = null;
        if (fullName.length() < 2 || fullName.length() > 100) {
            setFieldError(fullNameField, fullNameError, "Full name must contain 2 to 100 characters.");
            firstInvalid = fullNameField;
        }
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            setFieldError(usernameField, usernameError, "Use 3–50 letters, numbers, or underscores (no spaces).");
            if (firstInvalid == null) firstInvalid = usernameField;
        }
        if (!PhoneValidator.isValid(phoneNumber)) {
            setFieldError(phoneNumberField, phoneError, PhoneValidator.PHONE_ERROR_MESSAGE);
            if (firstInvalid == null) firstInvalid = phoneNumberField;
        }
        if (firstInvalid != null) {
            showStatus("Please correct the highlighted fields and try again.", FeedbackBanner.Type.ERROR);
            firstInvalid.requestFocus();
            return;
        }

        saving = true;
        updateControls();
        showStatus("Updating profile…", FeedbackBanner.Type.INFO);

        ChatSession.getInstance()
                .getClient()
                .updateProfile(fullName, username, phoneNumber)
                .whenComplete((updatedUser, error) -> Platform.runLater(() -> {
                    saving = false;
                    updateControls();

                    if (error != null) {
                        Throwable cause = error;
                        while (cause.getCause() != null) cause = cause.getCause();
                        showStatus(
                                cause.getMessage() != null ? cause.getMessage() : "Unable to update profile.",
                                FeedbackBanner.Type.ERROR
                        );
                        return;
                    }

                    ChatSession.getInstance().setCurrentUser(updatedUser);
                    showStatus("Profile updated successfully!", FeedbackBanner.Type.SUCCESS);
                }));
    }

    @FXML private Button cancelButton;

    @FXML private void cancelChanges() {
        showUser(ChatSession.getInstance().getCurrentUser());
    }

    private void showUser(User user) {
        boolean userExists = user != null;

        nameLabel.setText(userExists ? user.getFullName() : "No user logged in");
        usernameLabel.setText(userExists ? "@" + user.getUsername() : "");
        usernameLabel.setVisible(userExists);
        usernameLabel.setManaged(userExists);

        if (userExists) {
            avatarFallbackIcon.setVisible(false);
            if (profileAvatar.lookup(".avatar-initials") == null) {
                Label initials = new Label(Avatars.initialsOf(user.getFullName()));
                initials.getStyleClass().add("avatar-initials");
                profileAvatar.getChildren().add(initials);
            } else {
                ((Label) profileAvatar.lookup(".avatar-initials")).setText(Avatars.initialsOf(user.getFullName()));
            }
        } else {
            avatarFallbackIcon.setVisible(true);
            profileAvatar.getChildren().removeIf(node -> node.getStyleClass().contains("avatar-initials"));
        }

        fullNameField.setText(userExists ? user.getFullName() : "");
        usernameField.setText(userExists ? user.getUsername() : "");
        phoneNumberField.setText(userExists ? user.getPhoneNumber() : "");

        clearFieldError(fullNameField, fullNameError);
        clearFieldError(usernameField, usernameError);
        clearFieldError(phoneNumberField, phoneError);
        FeedbackBanner.hide(statusBox);
        statusLabel.setText("");
        updateControls();
    }

    private void updateControls() {
        boolean userExists = ChatSession.getInstance().getCurrentUser() != null;
        saveButton.setDisable(!userExists || saving);
        cancelButton.setDisable(!userExists || saving);
        fullNameField.setDisable(!userExists || saving);
        usernameField.setDisable(!userExists || saving);
        phoneNumberField.setDisable(!userExists || saving);
        saveButton.setText(saving ? "Saving changes…" : "Save changes");
    }

    private void bindClearOnType(TextField field, Label errorLabel) {
        field.textProperty().addListener((o, old, value) -> clearFieldError(field, errorLabel));
    }

    private void setFieldError(TextField field, Label errorLabel, String message) {
        errorLabel.setText(message);
        errorLabel.setVisible(true);
        errorLabel.setManaged(true);
        if (!field.getStyleClass().contains("error")) field.getStyleClass().add("error");
    }

    private void clearFieldError(TextField field, Label errorLabel) {
        errorLabel.setText("");
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);
        field.getStyleClass().remove("error");
    }

    private void showStatus(String message, FeedbackBanner.Type type) {
        if (message == null || message.isEmpty()) {
            FeedbackBanner.hide(statusBox);
            statusLabel.setText("");
            return;
        }
        FeedbackBanner.show(statusBox, statusIcon, statusLabel, type, message);
    }

    @Override
    public void close() {
        ChatSession.getInstance()
                .currentUserProperty()
                .removeListener(listener);
    }
}
