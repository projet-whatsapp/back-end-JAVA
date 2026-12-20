package com.whatsapp.controller;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import javafx.scene.Scene;
import javafx.stage.Window;
import com.google.gson.JsonElement;
import com.whatsapp.model.MessageStatus;
import javafx.scene.input.MouseEvent;
import java.time.LocalDateTime;
import java.util.function.BiConsumer;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public class MessagesController implements AutoCloseable {
    private static final double BUBBLE_WIDTH_RATIO = 0.72;
    private static final double NEAR_BOTTOM_THRESHOLD = 24;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("dd MMM HH:mm");

    @FXML private ComboBox<User> userSelector;
    @FXML private ComboBox<User> contactSelector;
    @FXML private ListView<Conversation> conversationList;
    @FXML private ListView<Message> messageList;
    @FXML private TextField contactInput;
    @FXML private TextArea messageInput;
    @FXML private Region statusDot;
    @FXML private Label connectionLabel;
    @FXML private Label contactErrorLabel;
    @FXML private HBox feedbackBanner;
    @FXML private FontIcon feedbackIcon;
    @FXML private Label feedbackLabel;
    @FXML private Button scrollBottomButton;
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
    private final BiConsumer<String, JsonElement> eventListener = (type, payload) -> onFx(() -> handleEvent(type, payload));
    private final PauseTransition feedbackTimer = new PauseTransition(Duration.seconds(5));

    private Conversation activeConversation;
    private ScrollBar verticalScrollBar;
    private int scrollListenerRetries;
    private int pendingNewMessages;
    private boolean connecting;
    private boolean selectingUser;
    private boolean sending;
    private boolean closed;
    private boolean updatingConversations;
    private long historyRequest;
    private long openedConversationId;
    private boolean windowFocused;
    private long lastViewingSent = -1;

    private enum FeedbackType {
        INFO("info", "mdi2i-information-outline"),
        SUCCESS("success", "mdi2c-check-circle-outline"),
        ERROR("error", "mdi2a-alert-circle-outline");

        private final String styleClass;
        private final String iconLiteral;

        FeedbackType(String styleClass, String iconLiteral) {
            this.styleClass = styleClass;
            this.iconLiteral = iconLiteral;
        }
    }

    @FXML
    private void initialize() {
        feedbackTimer.setOnFinished(event -> dismissFeedback());

        userSelector.setCellFactory(list -> userCell());
        userSelector.setButtonCell(userCell());
        contactSelector.setCellFactory(list -> userCell());
        contactSelector.setButtonCell(userCell());

        conversationList.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Conversation item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                setGraphic(null);
                if (empty || item == null) return;
                Label name = new Label(item.getTitle());
                name.getStyleClass().add("conversation-name");
                VBox cell = new VBox(2, name);
                cell.getStyleClass().add("conversation-cell");
                if (item.getUpdatedAt() != null) {
                    Label meta = new Label(item.getUpdatedAt().format(TIME_FORMAT));
                    meta.getStyleClass().add("conversation-meta");
                    cell.getChildren().add(meta);
                }
                setGraphic(cell);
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
                String time = message.getSentAt() == null ? "" : message.getSentAt().format(TIME_FORMAT);
                Label author = new Label(own ? "You" : message.getSenderName());
                author.getStyleClass().add("message-author");
                Label timeLabel = new Label(time);
                timeLabel.getStyleClass().add("message-author");
                HBox meta = new HBox(6, author, timeLabel);
                if (own) {
                    boolean seen = message.getStatus() == MessageStatus.READ;
                    boolean delivered = message.getStatus() == MessageStatus.DELIVERED;
                    Label tick = new Label(seen ? "✓✓" : "✓");
                    tick.setStyle("-fx-font-weight: bold; -fx-text-fill: " + ((seen || delivered) ? "#34B7F1" : "#8696A0") + ";");
                    Button delete = new Button();
                    delete.setGraphic(new FontIcon("mdi2d-delete-outline"));
                    delete.setStyle("-fx-background-color: transparent; -fx-padding: 0 2 0 2; -fx-cursor: hand;");
                    delete.setOnAction(e -> deleteMessage(message));
                    meta.getChildren().addAll(tick, delete);
                }
                String text = message.getContent() == null ? "" : message.getContent();
                TextArea content = new TextArea(text);
                content.setEditable(false);


                content.setWrapText(true);
                content.getStyleClass().add("message-text-area");

                VBox bubble = new VBox(4, meta, content);                bubble.getStyleClass().addAll("message-bubble", own ? "own-message" : "received-message");

                HBox row = new HBox(bubble);
                row.getStyleClass().addAll("message-row", own ? "own-row" : "received-row");

                double maxBubbleWidth = Math.max(220, messageList.getWidth() * BUBBLE_WIDTH_RATIO);
                layoutMessageContent(content, text, maxBubbleWidth - 28);
                Platform.runLater(() -> {
                    if (getGraphic() == row && messageList.getWidth() > 0) {
                        layoutMessageContent(content, text, messageList.getWidth() * BUBBLE_WIDTH_RATIO - 28);
                    }
                });
                setGraphic(row);
            }
        });

        conversationList.setPlaceholder(new Label("No conversations yet. Open a chat with a contact."));
        messageList.setPlaceholder(new Label("Choose a conversation to see its messages."));
        conversationList.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> Platform.runLater(this::openActiveConversation));
        messageList.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> openActiveConversation());
        messageInput.focusedProperty().addListener((o, was, focused) -> { if (focused) openActiveConversation(); });

        conversationList.getSelectionModel().selectedItemProperty().addListener((o, old, value) -> selectConversation(value));
        contactSelector.valueProperty().addListener((o, old, value) -> updateControls());
        userSelector.valueProperty().addListener((o, old, value) -> updateControls());
        messageInput.textProperty().addListener((o, old, value) -> updateControls());
        contactInput.textProperty().addListener((o, old, value) -> {
            clearContactError();
            updateControls();
        });
        messageInput.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER && event.isControlDown() && !sendButton.isDisabled()) {
                sendMessage();
                event.consume();
            }
        });
        messageList.sceneProperty().addListener((o, oldScene, scene) -> { if (scene != null) hookWindow(scene); });
        installScrollListener();
        client.addMessageListener(messageListener);
        client.addDisconnectListener(disconnectListener);
        client.addEventListener(eventListener);
        updateConnectionStatus("Disconnected", "disconnected");
        connect();
    }

    private void layoutMessageContent(TextArea area, String text, double maxTextWidth) {
        double safeMax = Math.max(120, maxTextWidth);
        Text measure = new Text(text.isEmpty() ? " " : text);
        measure.setFont(Font.font("Segoe UI", 14));
        double naturalWidth = Math.min(safeMax, Math.ceil(measure.getLayoutBounds().getWidth()) + 16);
        double width = Math.max(72, naturalWidth);
        area.setPrefWidth(width);
        area.setMaxWidth(width);
        area.applyCss();
        Node contentNode = area.lookup(".content");
        if (contentNode instanceof Region region) {
            area.setPrefHeight(Math.max(24, region.prefHeight(width) + 14));
        } else {
            int estimatedLines = Math.max(1, (int) Math.ceil(measure.getLayoutBounds().getWidth() / Math.max(1, width - 12)));
            area.setPrefHeight(estimatedLines * 20 + 12);
        }
    }

    private ListCell<User> userCell() {
        return new ListCell<>() {
            @Override protected void updateItem(User user, boolean empty) {
                super.updateItem(user, empty);
                setText(empty || user == null ? null : user.getFullName() + " (@" + user.getUsername() + ")");
            }
        };
    }

    public void focusContactInput() {
        onFx(() -> {
            if (!contactInput.isDisabled()) contactInput.requestFocus();
        });
    }

    @FXML
    private void connect() {
        if (connecting) return;
        connecting = true;
        updateConnectionStatus("Connecting to chat server…", "connecting");
        dismissFeedback();
        updateControls();
        client.connect().thenCompose(ignored -> client.listUsers()).whenComplete((users, error) -> onFx(() -> {
            connecting = false;
            if (error != null) {
                updateConnectionStatus("Chat server unavailable", "disconnected");
                showError(error);
            } else {
                updateConnectionStatus("Connected · choose an existing user", "connected");
                userSelector.getItems().setAll(users);
                userSelector.getSelectionModel().selectFirst();
                showFeedback(users.isEmpty()
                        ? "No users in the database. Use an account created by your team's registration feature, then refresh."
                        : "Choose the account to use for this chat window.", FeedbackType.INFO);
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
                updateConnectionStatus("Connected as @" + user.getUsername(), "connected");
                showFeedback("Add an existing contact by username or phone number to start chatting.", FeedbackType.INFO);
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
                showFeedback(users.isEmpty() ? "No existing users found in the database." : "Choose an existing user.",
                        FeedbackType.INFO);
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
        String validationError = validateContact(identifier);
        if (validationError != null) {
            showContactError(validationError);
            return;
        }
        clearContactError();
        updateControls();
        client.addContact(identifier).whenComplete((contact, error) -> onFx(() -> {
            if (error != null) {
                Throwable cause = rootCause(error);
                if (cause instanceof IllegalArgumentException) {
                    showContactError(cause.getMessage());
                } else {
                    showError(cause);
                }
            } else {
                contactInput.clear();
                showFeedback("Added " + contact.getFullName() + " to your contacts.", FeedbackType.SUCCESS);
                loadContacts();
            }
            updateControls();
        }));
    }

    private String validateContact(String identifier) {
        if (identifier.isEmpty()) return "Enter a username or phone number.";
        if (identifier.length() > 50) return "Username or phone number can contain at most 50 characters.";
        User current = session.getCurrentUser();
        if (current != null && (identifier.equals(current.getUsername()) || identifier.equals(current.getPhoneNumber()))) {
            return "Choose another user as your contact.";
        }
        return null;
    }

    private void showContactError(String message) {
        contactErrorLabel.setText(message);
        contactErrorLabel.setVisible(true);
        contactErrorLabel.setManaged(true);
        if (!contactInput.getStyleClass().contains("error")) contactInput.getStyleClass().add("error");
        contactInput.requestFocus();
    }

    private void clearContactError() {
        contactErrorLabel.setText("");
        contactErrorLabel.setVisible(false);
        contactErrorLabel.setManaged(false);
        contactInput.getStyleClass().remove("error");
    }

    @FXML
    private void openChat() {
        User contact = contactSelector.getValue();
        if (contact == null) return;
        complete(client.openDirectConversation(contact.getId()), conversation -> {
            openedConversationId = conversation.getId();
            markReadLogged(conversation.getId());
            loadConversations(conversation.getId());
        });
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
        resetNewMessageIndicator();
        updateControls();
        loadHistory(conversation);
        syncViewing();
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

            scrollToLatest();
            markReadIfOpened(conversation.getId());
        });
    }

    @FXML
    private void sendMessage() {
        if (activeConversation == null || sending || messageInput.getText().isBlank()) return;
        String content = messageInput.getText();
        if (content.length() > 10000) {
            showFeedback("Messages can contain at most 10,000 characters.", FeedbackType.ERROR);
            return;
        }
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
                showFeedback("Message saved and sent.", FeedbackType.SUCCESS);
            }
            updateControls();
        }));
    }

    private void receiveMessage(Message message) {
        if (session.getCurrentUser() == null) return;
        if (activeConversation != null && activeConversation.getId() == message.getConversationId()) {
            if (message.getSenderId() != session.getCurrentUser().getId()) {
                markReadIfOpened(message.getConversationId());
            }
            if (messageList.getItems().stream().noneMatch(existing -> existing.getId() == message.getId())) {
                boolean atBottom = isNearBottom();
                messageList.getItems().add(message);
                messageList.getItems().sort(Comparator.comparingLong(Message::getId));
                if (atBottom) {
                    scrollToLatest();
                } else {
                    pendingNewMessages++;
                    scrollBottomButton.setText(pendingNewMessages == 1
                            ? "1 new message"
                            : pendingNewMessages + " new messages");
                    scrollBottomButton.setVisible(true);
                    scrollBottomButton.setManaged(true);
                }
            }
        }
        loadConversations(0);
    }


    private void installScrollListener() {
        if (verticalScrollBar != null) return;
        for (Node node : messageList.lookupAll(".scroll-bar")) {
            if (node instanceof ScrollBar scrollBar && scrollBar.getOrientation() == Orientation.VERTICAL) {
                verticalScrollBar = scrollBar;
                verticalScrollBar.valueProperty().addListener((o, old, value) -> {
                    if (isNearBottom()) resetNewMessageIndicator();
                });
                return;
            }
        }
        if (!closed && scrollListenerRetries++ < 10) {
            Platform.runLater(this::installScrollListener);
        }
    }

    private boolean isNearBottom() {
        if (verticalScrollBar == null) installScrollListener();
        return verticalScrollBar == null || verticalScrollBar.isDisabled()
                || verticalScrollBar.getMax() - verticalScrollBar.getValue() <= NEAR_BOTTOM_THRESHOLD;
    }

    @FXML
    private void scrollToBottom() {
        scrollToLatest();
    }
    private void openActiveConversation() {
        if (activeConversation == null) return;
        openedConversationId = activeConversation.getId();
        syncViewing();
    }

    private void hookWindow(Scene scene) {
        if (scene.getWindow() != null) hookFocus(scene.getWindow());
        scene.windowProperty().addListener((o, oldWin, win) -> { if (win != null) hookFocus(win); });
    }

    private void hookFocus(Window window) {
        windowFocused = window.isFocused();
        window.focusedProperty().addListener((o, was, focused) -> {
            windowFocused = focused;
            syncViewing();
        });
    }

    /** Tells the server whether this user is really looking at the conversation (clicked + window active). */
    private void syncViewing() {
        long id = (windowFocused && activeConversation != null && openedConversationId == activeConversation.getId())
                ? openedConversationId : 0;
        if (id == lastViewingSent) return;
        lastViewingSent = id;
        client.setViewing(id).whenComplete((ok, error) -> {
            if (error != null) System.err.println("UI: setViewing failed: " + error);
        });
    }

    private void handleEvent(String type, JsonElement payload) {
        if (session.getCurrentUser() == null || payload == null || !payload.isJsonObject()) return;
        long conversationId = payload.getAsJsonObject().get("conversationId").getAsLong();
        if (activeConversation == null || activeConversation.getId() != conversationId) return;
        long me = session.getCurrentUser().getId();

        if ("MESSAGES_READ".equals(type) || "MESSAGES_DELIVERED".equals(type)) {
            long readerId = payload.getAsJsonObject().get("readerId").getAsLong();
            if (readerId == me) return;
            boolean toRead = "MESSAGES_READ".equals(type);
            boolean changed = false;
            for (Message m : messageList.getItems()) {
                if (m.getSenderId() != me) continue;
                MessageStatus s = m.getStatus();
                boolean upgrade = toRead ? s != MessageStatus.READ : (s == null || s == MessageStatus.SENT);
                if (upgrade) {
                    m.setStatus(toRead ? MessageStatus.READ : MessageStatus.DELIVERED);
                    changed = true;
                }
            }
            if (changed) messageList.refresh();
        } else if ("MESSAGE_DELETED".equals(type)) {
            long messageId = payload.getAsJsonObject().get("messageId").getAsLong();
            messageList.getItems().removeIf(m -> m.getId() == messageId);
        }
    }
    private void deleteMessage(Message message) {
        if (activeConversation == null) return;
        client.deleteMessage(activeConversation.getId(), message.getId()).whenComplete((ok, error) -> onFx(() -> {
            if (error != null) showError(error);
            else {
                messageList.getItems().removeIf(m -> m.getId() == message.getId());
                showFeedback("Message deleted.", FeedbackType.SUCCESS);
            }
        }));
    }
    private void markReadIfOpened(long conversationId) {
        if (openedConversationId == conversationId && windowFocused) markReadLogged(conversationId);
    }

    private void markReadLogged(long conversationId) {
        client.markRead(conversationId);
    }

    private void scrollToLatest() {
        if (!messageList.getItems().isEmpty()) messageList.scrollTo(messageList.getItems().size() - 1);
        resetNewMessageIndicator();
    }

    private void resetNewMessageIndicator() {
        pendingNewMessages = 0;
        scrollBottomButton.setVisible(false);
        scrollBottomButton.setManaged(false);
    }

    private void disconnected(String reason) {
        session.setCurrentUser(null);
        activeConversation = null;
        openedConversationId = 0;
        lastViewingSent = -1;
        historyRequest++;
        connecting = false;
        selectingUser = false;
        sending = false;
        userSelector.getItems().clear();
        contactSelector.getItems().clear();
        conversationList.getItems().clear();
        messageList.getItems().clear();
        conversationTitle.setText("Messages");
        clearContactError();
        resetNewMessageIndicator();
        updateConnectionStatus("Disconnected", "disconnected");
        showFeedback(reason + " Use Connect to try again.", FeedbackType.ERROR);
        updateControls();
    }

    private void updateConnectionStatus(String text, String stateClass) {
        connectionLabel.setText(text);
        statusDot.getStyleClass().setAll("status-dot", stateClass);
    }

    private void showFeedback(String message, FeedbackType type) {
        feedbackTimer.stop();
        feedbackBanner.getStyleClass().setAll("feedback-banner", type.styleClass);
        feedbackIcon.setIconLiteral(type.iconLiteral);
        feedbackLabel.setText(message);
        feedbackBanner.setVisible(true);
        feedbackBanner.setManaged(true);
        if (type != FeedbackType.ERROR) feedbackTimer.playFromStart();
    }

    @FXML
    private void dismissFeedback() {
        feedbackTimer.stop();
        feedbackBanner.setVisible(false);
        feedbackBanner.setManaged(false);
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
        addContactButton.setDisable(!selected || contactInput.getText().isBlank());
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
        Throwable cause = rootCause(error);
        showFeedback(cause.getMessage() == null ? "The request could not be completed." : cause.getMessage(),
                FeedbackType.ERROR);
    }

    private Throwable rootCause(Throwable error) {
        while (error.getCause() != null) error = error.getCause();
        return error;
    }

    private void onFx(Runnable action) {
        Platform.runLater(() -> { if (!closed) action.run(); });
    }

    @Override
    public void close() {
        closed = true;
        feedbackTimer.stop();
        client.removeMessageListener(messageListener);
        client.removeDisconnectListener(disconnectListener);
        client.removeEventListener(eventListener);
    }
}