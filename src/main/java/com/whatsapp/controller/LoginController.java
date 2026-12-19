package com.whatsapp.controller;

import com.whatsapp.model.User;
import com.whatsapp.ui.auth.AuthService;
import com.whatsapp.ui.auth.SocketAuthService;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import org.kordamp.ikonli.javafx.FontIcon;

import java.util.Objects;
import java.util.function.Consumer;

public class LoginController {

    @FXML private TextField identifierField;
    @FXML private PasswordField passwordField;
    @FXML private TextField visiblePasswordField;
    @FXML private Button togglePasswordButton;
    @FXML private FontIcon togglePasswordIcon;
    @FXML private Label identifierError;
    @FXML private Label passwordError;
    @FXML private HBox authBanner;
    @FXML private FontIcon authBannerIcon;
    @FXML private Label authBannerLabel;
    @FXML private Button submitButton;
    @FXML private Button devModeButton;

    private AuthService authService = new SocketAuthService();
    private Runnable onShowSignup = () -> { };
    private Runnable onDevMode = () -> { };
    private Consumer<User> onAuthenticated = user -> { };
    private boolean submitting;

    @FXML
    private void initialize() {
        visiblePasswordField.textProperty().bindBidirectional(passwordField.textProperty());
        submitButton.setDefaultButton(true);
        identifierField.textProperty().addListener((o, old, value) -> {
            clearFieldError(identifierField, identifierError);
            hideBannerIfInvalidState();
        });
        passwordField.textProperty().addListener((o, old, value) -> {
            clearFieldError(passwordField, passwordError);
            hideBannerIfInvalidState();
        });
    }

    public void setAuthService(AuthService authService) {
        this.authService = Objects.requireNonNull(authService);
    }

    public void setOnShowSignup(Runnable onShowSignup) {
        this.onShowSignup = Objects.requireNonNull(onShowSignup);
    }

    public void setOnDevMode(Runnable onDevMode) {
        this.onDevMode = Objects.requireNonNull(onDevMode);
    }

    public void setOnAuthenticated(Consumer<User> onAuthenticated) {
        this.onAuthenticated = Objects.requireNonNull(onAuthenticated);
    }

    public void showNotice(String message, boolean success) {
        showBanner(message, success);
    }

    public void prefillIdentifier(String identifier) {
        identifierField.setText(identifier == null ? "" : identifier);
        identifierField.positionCaret(identifierField.getText().length());
    }

    @FXML
    private void togglePassword() {
        boolean show = !visiblePasswordField.isVisible();
        visiblePasswordField.setVisible(show);
        visiblePasswordField.setManaged(show);
        passwordField.setVisible(!show);
        passwordField.setManaged(!show);
        togglePasswordIcon.setIconLiteral(show ? "mdi2e-eye-off-outline" : "mdi2e-eye-outline");
        togglePasswordButton.setAccessibleText(show ? "Hide password" : "Show password");
        int caret = (show ? passwordField : visiblePasswordField).getCaretPosition();
        TextField target = show ? visiblePasswordField : passwordField;
        target.requestFocus();
        target.positionCaret(Math.min(caret, target.getText().length()));
    }

    @FXML
    private void submit() {
        if (submitting) return;
        String identifier = identifierField.getText().trim();
        String password = passwordField.getText();

        boolean valid = true;
        if (identifier.isEmpty()) {
            setFieldError(identifierField, identifierError, "Enter your username or phone number.");
            valid = false;
        } else if (identifier.length() > 50) {
            setFieldError(identifierField, identifierError, "Username or phone number can contain at most 50 characters.");
            valid = false;
        }
        if (password.isEmpty()) {
            setFieldError(passwordField, passwordError, "Enter your password.");
            valid = false;
        }
        if (!valid) {
            showBanner("Please correct the highlighted fields and try again.", false);
            if (!identifierError.isVisible()) passwordField.requestFocus();
            else identifierField.requestFocus();
            return;
        }

        submitting = true;
        updateControls();
        showBanner("Signing in…", true);
        authService.login(identifier, password).whenComplete((user, error) -> Platform.runLater(() -> {
            submitting = false;
            updateControls();
            if (error != null) {
                showBanner(rootMessage(error), false);
            } else {
                onAuthenticated.accept(user);
            }
        }));
    }

    @FXML
    private void showSignup() {
        onShowSignup.run();
    }

    @FXML
    private void continueAsDev() {
        onDevMode.run();
    }

    private void updateControls() {
        submitButton.setDisable(submitting);
        devModeButton.setDisable(submitting);
        submitButton.setText(submitting ? "Signing in…" : "Sign in");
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

    private void hideBannerIfInvalidState() {
        if (!submitting && identifierError.isVisible() && passwordError.isVisible()) {
            showBanner("Please correct the highlighted fields and try again.", false);
        }
    }

    private void showBanner(String message, boolean positive) {
        authBanner.getStyleClass().setAll("feedback-banner", "auth-banner", positive ? "info" : "error");
        authBannerIcon.setIconLiteral(positive ? "mdi2i-information-outline" : "mdi2a-alert-circle-outline");
        authBannerLabel.setText(message);
        authBanner.setVisible(true);
        authBanner.setManaged(true);
    }

    private String rootMessage(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error.getMessage() == null ? "Sign-in could not be completed." : error.getMessage();
    }
}
