package com.whatsapp.controller;

import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;
import javafx.beans.value.ChangeListener;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import java.util.Objects;

public class ProfileController implements AutoCloseable {
    @FXML private Label nameLabel;
    @FXML private Label usernameLabel;
    @FXML private Label phoneLabel;
    @FXML private VBox detailsBox;
    @FXML private Button signOutButton;
    private Runnable onSignOut = () -> { };
    private final ChangeListener<User> listener = (observable, old, user) -> showUser(user);

    @FXML private void initialize() {
        ChatSession.getInstance().currentUserProperty().addListener(listener);
        showUser(ChatSession.getInstance().getCurrentUser());
    }

    public void setOnSignOut(Runnable onSignOut) {
        this.onSignOut = Objects.requireNonNull(onSignOut);
    }

    @FXML
    private void signOut() {
        onSignOut.run();
    }

    private void showUser(User user) {
        nameLabel.setText(user == null ? "Choose a user on the Messages screen" : user.getFullName());
        usernameLabel.setText(user == null ? "" : "@" + user.getUsername());
        usernameLabel.setVisible(user != null);
        usernameLabel.setManaged(user != null);
        phoneLabel.setText(user == null ? "" : user.getPhoneNumber());
        if (detailsBox != null) {
            detailsBox.setVisible(user != null);
            detailsBox.setManaged(user != null);
        }
    }

    @Override public void close() {
        ChatSession.getInstance().currentUserProperty().removeListener(listener);
    }
}
