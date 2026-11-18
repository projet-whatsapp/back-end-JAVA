package com.whatsapp.controller;

import com.whatsapp.client.ChatClient;
import com.whatsapp.protocol.ChatProtocol;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

public class MessagesViewController {
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final int HISTORY_LIMIT = 500;

    @FXML private TextField hostField;
    @FXML private TextField portField;
    @FXML private TextField messageField;
    @FXML private Button connectButton;
    @FXML private Button pingButton;
    @FXML private Button sendButton;
    @FXML private Label connectionStatus;
    @FXML private Label connectionHint;
    @FXML private Label identityLabel;
    @FXML private Label characterCount;
    @FXML private ScrollPane messageScroll;
    @FXML private VBox messageList;
    @FXML private VBox emptyState;

    private ChatClient client;
    private UUID ownId;
    private boolean connected;
    private boolean connecting;
    private long connectionGeneration;

    @FXML
    private void initialize() {
        messageField.textProperty().addListener((observable, oldValue, newValue) -> updateComposer());
        messageList.heightProperty().addListener((observable, oldValue, newValue) -> messageScroll.setVvalue(1));
        updateControls();
    }

    @FXML
    private void handleConnect() {
        if (client != null) {
            client.close();
            return;
        }

        String host = hostField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
            if (host.isEmpty() || port < 1 || port > 65535) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            connectionHint.setText("Enter a server address and a port from 1 to 65535.");
            return;
        }

        long generation = ++connectionGeneration;
        connecting = true;
        connectionStatus.setText("Connecting...");
        connectionHint.setText("Connecting to " + host + ":" + port + "...");
        updateControls();

        client = new ChatClient(new ChatClient.Listener() {
            @Override
            public void onConnected(UUID clientId) {
                onUi(generation, () -> {
                    if (client == null || !client.isConnected()) {
                        return;
                    }
                    ownId = clientId;
                    connected = true;
                    connecting = false;
                    connectionStatus.setText("Connected");
                    identityLabel.setText("You are Client " + shortId(clientId));
                    connectionHint.setText("Connected to " + host + ":" + port + ". Send your first message.");
                    updateControls();
                    messageField.requestFocus();
                });
            }

            @Override
            public void onMessage(UUID senderId, String text) {
                onUi(generation, () -> addMessage(senderId, text));
            }

            @Override
            public void onServerResponse(String response) {
                onUi(generation, () -> {
                    if (response.equals("PONG")) {
                        connectionHint.setText("Connection test passed. The server replied to your ping.");
                    } else if (response.startsWith("ERROR|")) {
                        connectionHint.setText(response.substring("ERROR|".length()));
                    } else {
                        connectionHint.setText("Server response: " + response);
                    }
                });
            }

            @Override
            public void onDisconnected(String reason) {
                onUi(generation, () -> {
                    client = null;
                    connected = false;
                    connecting = false;
                    connectionStatus.setText("Disconnected");
                    identityLabel.setText("Connect to join the conversation");
                    connectionHint.setText(reason + " Start the server and press Connect to try again.");
                    updateControls();
                });
            }
        });
        client.connect(host, port);
    }

    @FXML
    private void handleSend() {
        if (!connected || client == null) {
            return;
        }
        try {
            client.sendMessage(messageField.getText().strip());
            messageField.clear();
            connectionHint.setText("Message sent. Waiting for the server to return it...");
        } catch (IllegalArgumentException | IllegalStateException e) {
            connectionHint.setText(e.getMessage());
        }
    }

    @FXML
    private void handlePing() {
        if (!connected || client == null) {
            return;
        }
        try {
            client.ping();
            connectionHint.setText("Testing the connection...");
        } catch (IllegalStateException e) {
            connectionHint.setText(e.getMessage());
        }
    }

    private void addMessage(UUID senderId, String text) {
        boolean ownMessage = senderId.equals(ownId);
        Label sender = new Label(ownMessage ? "You" : "Client " + shortId(senderId));
        sender.getStyleClass().add("message-sender");
        Label body = new Label(text);
        body.setWrapText(true);
        body.setMinWidth(0);
        body.setMaxWidth(Double.MAX_VALUE);
        body.getStyleClass().add("message-body");
        Label time = new Label(LocalTime.now().format(TIME_FORMAT)
                + (ownMessage ? "  ·  Received by server" : ""));
        time.getStyleClass().add("message-time");

        VBox bubble = new VBox(5, sender, body, time);
        bubble.getStyleClass().addAll("message-bubble", ownMessage ? "outgoing-message" : "incoming-message");
        bubble.maxWidthProperty().bind(messageScroll.widthProperty().multiply(0.72));
        HBox row = new HBox(bubble);
        row.setAlignment(ownMessage ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        messageList.getChildren().add(row);
        if (messageList.getChildren().size() > HISTORY_LIMIT) {
            messageList.getChildren().removeFirst();
        }
        emptyState.setVisible(false);
        emptyState.setManaged(false);
        if (ownMessage) {
            connectionHint.setText("Your message reached the server and came back successfully.");
        }
    }

    private void updateControls() {
        hostField.setDisable(connected || connecting);
        portField.setDisable(connected || connecting);
        connectButton.setText(connecting ? "Cancel" : connected ? "Disconnect" : "Connect");
        pingButton.setDisable(!connected);
        messageField.setDisable(!connected);
        connectionStatus.getStyleClass().remove("status-connected");
        if (connected) {
            connectionStatus.getStyleClass().add("status-connected");
        }
        updateComposer();
    }

    private void updateComposer() {
        String text = messageField.getText();
        characterCount.setText(text.length() + " / " + ChatProtocol.MAX_MESSAGE_LENGTH);
        sendButton.setDisable(!connected || text.isBlank() || text.length() > ChatProtocol.MAX_MESSAGE_LENGTH);
    }

    private void onUi(long generation, Runnable action) {
        // Socket callbacks arrive on background threads; JavaFX controls must be updated here.
        Platform.runLater(() -> {
            if (generation == connectionGeneration) {
                action.run();
            }
        });
    }

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }

    public void dispose() {
        connectionGeneration++;
        if (client != null) {
            client.close();
            client = null;
        }
    }
}
