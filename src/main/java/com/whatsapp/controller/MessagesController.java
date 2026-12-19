package com.whatsapp.controller;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.VBox;

import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public class MessagesController implements AutoCloseable {
    @FXML private ComboBox<User> userSelector;
    @FXML private ComboBox<User> contactSelector;
    @FXML private ListView<Conversation> conversationList;
    @FXML private ListView<Message> messageList;
    @FXML private TextField contactInput;
    @FXML private TextArea messageInput;
    @FXML private Label connectionLabel;
    @FXML private Label feedbackLabel;
    @FXML private Label conversationTitle;
    @FXML private Button connectButton;
    @FXML private Button useUserButton;
    @FXML private Button refreshButton;
    @FXML private Button addContactButton;
    @FXML private Button openChatButton;
    @FXML private Button sendButton;

    private final ChatSession session = ChatSession.getInstance();
    private final ChatClient client = session.getClient();
    private final Consumer<Message> messageListener = message -> onFx(() -> receiveMessage(message));
    private final Consumer<String> disconnectListener = reason -> onFx(() -> disconnected(reason));
    private Conversation activeConversation;
    private boolean connecting;
    private boolean selectingUser;
    private boolean sending;
    private boolean closed;
    private boolean updatingConversations;
    private long historyRequest;

    @FXML
    private void initialize() {
        userSelector.setCellFactory(list -> userCell());
        userSelector.setButtonCell(userCell());
        contactSelector.setCellFactory(list -> userCell());
        contactSelector.setButtonCell(userCell());
        conversationList.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Conversation item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.getTitle());
            }
        });
        messageList.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Message message, boolean empty) {
                super.updateItem(message, empty);
                setText(null);
                setGraphic(null);
                if (empty || message == null) return;
                boolean own = session.getCurrentUser() != null
                        && message.getSenderId() == session.getCurrentUser().getId();
                String time = message.getSentAt() == null ? ""
                        : message.getSentAt().format(DateTimeFormatter.ofPattern("dd MMM HH:mm"));
                String status = own && message.getStatus() != null ? " · " + message.getStatus() : "";
                Label author = new Label((own ? "You" : message.getSenderName()) + " · " + time + status);                author.getStyleClass().add("message-author");
                Label content = new Label(message.getContent());
                content.setWrapText(true);
                content.setMaxWidth(520);
                content.getStyleClass().add("message-content");
                VBox bubble = new VBox(5, author, content);
                bubble.getStyleClass().addAll("message-bubble", own ? "own-message" : "received-message");
                setGraphic(bubble);
            }
        });
        conversationList.setPlaceholder(new Label("No conversations yet. Open a chat with a contact."));
        messageList.setPlaceholder(new Label("Choose a conversation to see its messages."));
        conversationList.getSelectionModel().selectedItemProperty().addListener((o, old, value) -> selectConversation(value));
        contactSelector.valueProperty().addListener((o, old, value) -> updateControls());
        userSelector.valueProperty().addListener((o, old, value) -> updateControls());
        messageInput.textProperty().addListener((o, old, value) -> updateControls());
        messageInput.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER && event.isControlDown() && !sendButton.isDisabled()) {
                sendMessage();
                event.consume();
            }
        });
        client.addMessageListener(messageListener);
        client.addDisconnectListener(disconnectListener);
        connect();
    }

    private ListCell<User> userCell() {
        return new ListCell<>() {
            @Override protected void updateItem(User user, boolean empty) {
                super.updateItem(user, empty);
                setText(empty || user == null ? null : user.getFullName() + " (@" + user.getUsername() + ")");
            }
        };
    }

    @FXML
    private void connect() {
        if (connecting) return;
        connecting = true;
        connectionLabel.setText("Connecting to chat server…");
        feedbackLabel.setText("");
        updateControls();
        client.connect().thenCompose(ignored -> client.listUsers()).whenComplete((users, error) -> onFx(() -> {
            connecting = false;
            if (error != null) {
                connectionLabel.setText("Chat server unavailable");
                showError(error);
            } else {
                connectionLabel.setText("Connected · choose an existing user");
                userSelector.getItems().setAll(users);
                userSelector.getSelectionModel().selectFirst();
                feedbackLabel.setText(users.isEmpty()
                        ? "No users in the database. Use an account created by your team's registration feature, then refresh."
                        : "Choose the account to use for this chat window.");
            }
            updateControls();
        }));
    }

    @FXML
    private void useUser() {
        User selected = userSelector.getValue();
        if (selected == null || selectingUser) return;
        selectingUser = true;
        updateControls();
        client.selectUser(selected.getId()).whenComplete((user, error) -> onFx(() -> {
            selectingUser = false;
            if (error != null) showError(error);
            else {
                session.setCurrentUser(user);
                connectionLabel.setText("Connected as @" + user.getUsername());
                feedbackLabel.setText("Add an existing contact by username or phone number to start chatting.");
                refresh();
            }
            updateControls();
        }));
    }

    @FXML
    private void refresh() {
        if (!client.isConnected()) { connect(); return; }
        if (session.getCurrentUser() == null) {
            complete(client.listUsers(), users -> {
                userSelector.getItems().setAll(users);
                userSelector.getSelectionModel().selectFirst();
                feedbackLabel.setText(users.isEmpty() ? "No existing users found in the database." : "Choose an existing user.");
                updateControls();
            });
            return;
        }
        loadContacts();
        loadConversations(0);
        if (activeConversation != null) loadHistory(activeConversation);
    }

    private void loadContacts() {
        complete(client.listContacts(), contacts -> {
            contactSelector.getItems().setAll(contacts);
            contactSelector.getSelectionModel().selectFirst();
            updateControls();
        });
    }

    @FXML
    private void addContact() {
        String identifier = contactInput.getText().trim();
        if (identifier.isEmpty()) { feedbackLabel.setText("Enter a username or phone number."); return; }
        complete(client.addContact(identifier), contact -> {
            contactInput.clear();
            feedbackLabel.setText("Added " + contact.getFullName() + " to your contacts.");
            loadContacts();
        });
    }

    @FXML
    private void openChat() {
        User contact = contactSelector.getValue();
        if (contact == null) return;
        complete(client.openDirectConversation(contact.getId()), conversation -> loadConversations(conversation.getId()));
    }

    private void loadConversations(long requestedId) {
        complete(client.listConversations(), conversations -> {
            // Passive refreshes preserve the chat selected now, not the one selected before the request.
            long selectedId = requestedId > 0 ? requestedId : activeConversation == null ? 0 : activeConversation.getId();
            updatingConversations = true;
            try {
                conversationList.getItems().setAll(conversations);
                conversations.stream().filter(item -> item.getId() == selectedId).findFirst()
                        .ifPresentOrElse(item -> conversationList.getSelectionModel().select(item),
                                () -> conversationList.getSelectionModel().selectFirst());
            } finally {
                updatingConversations = false;
            }
            selectConversation(conversationList.getSelectionModel().getSelectedItem());
        });
    }

    private void selectConversation(Conversation conversation) {
        if (updatingConversations) return;
        if (conversation == null || (activeConversation != null && activeConversation.getId() == conversation.getId())) return;
        activeConversation = conversation;
        conversationTitle.setText(conversation.getTitle());
        messageList.getItems().clear();
        messageInput.clear();
        updateControls();
        loadHistory(conversation);
    }

    private void loadHistory(Conversation conversation) {
        long request = ++historyRequest;
        complete(client.listMessages(conversation.getId()), messages -> {
            if (request != historyRequest || activeConversation == null
                    || activeConversation.getId() != conversation.getId()) return;
            // Preserve events that arrived while the history request was in flight.
            TreeMap<Long, Message> merged = new TreeMap<>();
            messageList.getItems().forEach(message -> merged.put(message.getId(), message));
            messages.forEach(message -> merged.put(message.getId(), message));
            messageList.getItems().setAll(merged.values());
            messageList.getItems().forEach(message -> merged.put(message.getId(), message));
            messageList.getItems().setAll(merged.values());
            scrollToLatest();
            client.markRead(conversation.getId());
        });
    }

    @FXML
    private void sendMessage() {
        if (activeConversation == null || sending || messageInput.getText().isBlank()) return;
        String content = messageInput.getText();
        if (content.length() > 10000) { feedbackLabel.setText("Messages can contain at most 10,000 characters."); return; }
        long conversationId = activeConversation.getId();
        sending = true;
        updateControls();
        client.sendMessage(conversationId, content).whenComplete((message, error) -> onFx(() -> {
            sending = false;
            if (error != null) showError(error);
            else {
                if (activeConversation != null && activeConversation.getId() == conversationId
                        && messageInput.getText().equals(content)) messageInput.clear();
                receiveMessage(message);
                feedbackLabel.setText("Message saved and sent.");
            }
            updateControls();
        }));
    }

    private void receiveMessage(Message message) {
        if (session.getCurrentUser() == null) return;
        if (activeConversation != null && activeConversation.getId() == message.getConversationId()) {
            if (message.getSenderId() != session.getCurrentUser().getId()) {
                client.markRead(message.getConversationId());
            }
            if (messageList.getItems().stream().noneMatch(existing -> existing.getId() == message.getId())) {
                messageList.getItems().add(message);
                messageList.getItems().sort(Comparator.comparingLong(Message::getId));
                scrollToLatest();
            }
        }
        loadConversations(0);
    }
    private void scrollToLatest() {
        if (!messageList.getItems().isEmpty()) messageList.scrollTo(messageList.getItems().size() - 1);
    }

    private void disconnected(String reason) {
        session.setCurrentUser(null);
        activeConversation = null;
        historyRequest++;
        connecting = false;
        selectingUser = false;
        sending = false;
        userSelector.getItems().clear();
        contactSelector.getItems().clear();
        conversationList.getItems().clear();
        messageList.getItems().clear();
        conversationTitle.setText("Messages");
        connectionLabel.setText("Disconnected");
        feedbackLabel.setText(reason + " Use Connect to try again.");
        updateControls();
    }

    private void updateControls() {
        boolean connected = client.isConnected();
        boolean selected = connected && session.getCurrentUser() != null;
        connectButton.setDisable(connecting || connected);
        refreshButton.setDisable(!connected || selectingUser);
        userSelector.setDisable(!connected || selected || selectingUser);
        useUserButton.setDisable(!connected || selected || selectingUser || userSelector.getValue() == null);
        contactSelector.setDisable(!selected);
        contactInput.setDisable(!selected);
        addContactButton.setDisable(!selected);
        openChatButton.setDisable(!selected || contactSelector.getValue() == null);
        messageInput.setDisable(!selected || activeConversation == null || sending);
        sendButton.setDisable(!selected || activeConversation == null || sending || messageInput.getText().isBlank());
    }

    private <T> void complete(CompletableFuture<T> future, Consumer<T> action) {
        future.whenComplete((value, error) -> onFx(() -> {
            if (error != null) showError(error); else action.accept(value);
        }));
    }

    private void showError(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        feedbackLabel.setText(error.getMessage() == null ? "The request could not be completed." : error.getMessage());
    }

    private void onFx(Runnable action) {
        Platform.runLater(() -> { if (!closed) action.run(); });
    }

    @Override
    public void close() {
        closed = true;
        client.removeMessageListener(messageListener);
        client.removeDisconnectListener(disconnectListener);
    }
}
