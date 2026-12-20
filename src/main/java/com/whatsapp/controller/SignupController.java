
package com.whatsapp.controller;

import com.whatsapp.model.User;
import com.whatsapp.ui.auth.AuthService;
import com.whatsapp.ui.auth.SocketAuthService;

import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import org.kordamp.ikonli.javafx.FontIcon;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public class SignupController {

    private static final Pattern USERNAME_PATTERN =
            Pattern.compile("^[a-zA-Z0-9_]{3,50}$");

    private static final Pattern PHONE_PATTERN =
            Pattern.compile("^\\d{10}$");

    @FXML private ScrollPane scrollPane;
    @FXML private VBox scrollContent;

    @FXML private TextField fullNameField;
    @FXML private TextField usernameField;
    @FXML private TextField phoneField;

    @FXML private PasswordField passwordField;
    @FXML private TextField visiblePasswordField;

    @FXML private PasswordField confirmPasswordField;
    @FXML private TextField visibleConfirmField;

    @FXML private Button togglePasswordButton;
    @FXML private FontIcon togglePasswordIcon;

    @FXML private Button toggleConfirmButton;
    @FXML private FontIcon toggleConfirmIcon;

    @FXML private Label fullNameError;
    @FXML private Label usernameError;
    @FXML private Label phoneError;
    @FXML private Label passwordError;
    @FXML private Label confirmPasswordError;

    @FXML private HBox authBanner;
    @FXML private FontIcon authBannerIcon;
    @FXML private Label authBannerLabel;

    @FXML private Button submitButton;

    private AuthService authService = new SocketAuthService();

    private Runnable onShowLogin = () -> { };

    private Consumer<User> onRegistered = user -> { };

    private boolean submitting;

    @FXML
    private void initialize() {

        visiblePasswordField.textProperty()
                .bindBidirectional(passwordField.textProperty());

        visibleConfirmField.textProperty()
                .bindBidirectional(confirmPasswordField.textProperty());

        submitButton.setDefaultButton(true);

        scrollPane.viewportBoundsProperty().addListener((o, old, bounds) ->
                scrollContent.setMinHeight(bounds.getHeight()));

        bindClearOnType(fullNameField, fullNameError);
        bindClearOnType(usernameField, usernameError);
        bindClearOnType(phoneField, phoneError);

        passwordField.textProperty().addListener(
                (o, old, value) ->
                        clearFieldError(passwordField, passwordError)
        );

        bindClearOnType(confirmPasswordField, confirmPasswordError);
    }

    public void setAuthService(AuthService authService) {
        this.authService = Objects.requireNonNull(authService);
    }

    public void setOnShowLogin(Runnable onShowLogin) {
        this.onShowLogin = Objects.requireNonNull(onShowLogin);
    }

    public void setOnRegistered(Consumer<User> onRegistered) {
        this.onRegistered = Objects.requireNonNull(onRegistered);
    }

    private void bindClearOnType(TextField field, Label errorLabel) {
        field.textProperty().addListener(
                (o, old, value) -> clearFieldError(field, errorLabel)
        );
    }

    @FXML
    private void togglePassword() {

        boolean show = toggleVisibility(
                passwordField,
                visiblePasswordField,
                togglePasswordButton,
                togglePasswordIcon
        );

        if (show) {
            visiblePasswordField.positionCaret(
                    visiblePasswordField.getText().length()
            );
        }
    }

    @FXML
    private void toggleConfirmPassword() {

        boolean show = toggleVisibility(
                confirmPasswordField,
                visibleConfirmField,
                toggleConfirmButton,
                toggleConfirmIcon
        );

        if (show) {
            visibleConfirmField.positionCaret(
                    visibleConfirmField.getText().length()
            );
        }
    }

    private boolean toggleVisibility(
            PasswordField hidden,
            TextField visible,
            Button button,
            FontIcon icon
    ) {

        boolean show = !visible.isVisible();

        int caret = hidden.getCaretPosition();

        visible.setVisible(show);
        visible.setManaged(show);

        hidden.setVisible(!show);
        hidden.setManaged(!show);

        icon.setIconLiteral(
                show ? "mdi2e-eye-off-outline" : "mdi2e-eye-outline"
        );

        button.setAccessibleText(
                (show ? "Hide " : "Show ")
                        + (hidden == passwordField
                        ? "password"
                        : "confirm password")
        );

        TextField target = show ? visible : hidden;

        target.requestFocus();

        target.positionCaret(
                Math.min(caret, target.getText().length())
        );

        return show;
    }

    @FXML
    private void submit() {

        if (submitting) return;

        String fullName = fullNameField.getText().trim();
        String username = usernameField.getText().trim();
        String phone = phoneField.getText().trim();

        String password = passwordField.getText();
        String confirm = confirmPasswordField.getText();

        TextField firstInvalid = null;

        if (fullName.length() < 2 || fullName.length() > 100) {

            setFieldError(
                    fullNameField,
                    fullNameError,
                    "Full name must contain 2 to 100 characters."
            );

            firstInvalid = fullNameField;
        }

        if (!USERNAME_PATTERN.matcher(username).matches()) {

            setFieldError(
                    usernameField,
                    usernameError,
                    "Use 3–50 letters, numbers, or underscores (no spaces)."
            );

            if (firstInvalid == null) {
                firstInvalid = usernameField;
            }
        }

        // Phone number: exactly 10 digits
        if (!PHONE_PATTERN.matcher(phone).matches()) {

            setFieldError(
                    phoneField,
                    phoneError,
                    "Enter a phone number containing exactly 10 digits."
            );

            if (firstInvalid == null) {
                firstInvalid = phoneField;
            }
        }

        if (password.length() < 8 || password.length() > 72) {

            setFieldError(
                    passwordField,
                    passwordError,
                    "Password must contain 8 to 72 characters."
            );

            if (firstInvalid == null) {
                firstInvalid = passwordField;
            }
        }

        if (!confirm.equals(password) || confirm.isEmpty()) {

            setFieldError(
                    confirmPasswordField,
                    confirmPasswordError,
                    confirm.isEmpty()
                            ? "Re-enter your password."
                            : "Passwords do not match."
            );

            if (firstInvalid == null) {
                firstInvalid = confirmPasswordField;
            }
        }

        if (firstInvalid != null) {

            showBanner(
                    "Please correct the highlighted fields and try again.",
                    false
            );

            firstInvalid.requestFocus();
            return;
        }

        submitting = true;

        updateControls();

        showBanner("Creating your account…", true);

        authService.register(
                fullName,
                username,
                phone,
                password
        ).whenComplete((user, error) -> Platform.runLater(() -> {

            submitting = false;

            updateControls();

            if (error != null) {

                showBanner(rootMessage(error), false);

            } else {

                onRegistered.accept(user);
            }
        }));
    }

    @FXML
    private void showLogin() {
        onShowLogin.run();
    }

    private void updateControls() {

        submitButton.setDisable(submitting);

        submitButton.setText(
                submitting ? "Creating account…" : "Create account"
        );
    }

    private void setFieldError(
            TextField field,
            Label errorLabel,
            String message
    ) {

        errorLabel.setText(message);
        errorLabel.setVisible(true);
        errorLabel.setManaged(true);

        if (!field.getStyleClass().contains("error")) {
            field.getStyleClass().add("error");
        }
    }

    private void clearFieldError(
            TextField field,
            Label errorLabel
    ) {

        errorLabel.setText("");
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);

        field.getStyleClass().remove("error");
    }

    private void showBanner(String message, boolean positive) {

        authBanner.getStyleClass().setAll(
                "feedback-banner",
                "auth-banner",
                positive ? "info" : "error"
        );

        authBannerIcon.setIconLiteral(
                positive
                        ? "mdi2i-information-outline"
                        : "mdi2a-alert-circle-outline"
        );

        authBannerLabel.setText(message);

        authBanner.setVisible(true);
        authBanner.setManaged(true);
    }

    private String rootMessage(Throwable error) {

        while (error.getCause() != null) {
            error = error.getCause();
        }

        return error.getMessage() == null
                ? "Registration could not be completed."
                : error.getMessage();
    }
}
