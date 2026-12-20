
package com.whatsapp.controller;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.ui.Avatars;
import com.whatsapp.ui.ChatSession;
import com.whatsapp.ui.FeedbackBanner;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.util.Duration;

import org.kordamp.ikonli.javafx.FontIcon;

import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.io.File;
import javafx.stage.FileChooser;
import javafx.stage.Window;

import javafx.geometry.Pos;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.scene.media.MediaView;

public class MessagesController implements AutoCloseable {

    private static final double BUBBLE_WIDTH_RATIO = 0.72;
    private static final double NEAR_BOTTOM_THRESHOLD = 24;
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM HH:mm");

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
    @FXML private Label conversationSubtitle;
    @FXML private Button devToolsToggle;
    @FXML private FontIcon devToolsChevron;
    @FXML private VBox devToolsPanel;
    @FXML private Button connectButton;
    @FXML private Button useUserButton;
    @FXML private Button refreshButton;
    @FXML private Button addContactButton;
    @FXML private Button openChatButton;
    @FXML private Button sendButton;
    @FXML private MenuButton attachMenuButton;
    @FXML private HBox attachmentPreview;


    private File selectedFile;
    private MediaPlayer previewMediaPlayer;
    private final ChatSession session = ChatSession.getInstance();
    private final ChatClient client = session.getClient();

    private final Consumer<Message> messageListener =
            message -> onFx(() -> receiveMessage(message));

    private final Consumer<String> disconnectListener =
            reason -> onFx(() -> disconnected(reason));

    private final PauseTransition feedbackTimer =
            new PauseTransition(Duration.seconds(5));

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

    @FXML
    private void initialize() {

        feedbackTimer.setOnFinished(event -> dismissFeedback());

        userSelector.setCellFactory(list -> userCell());
        userSelector.setButtonCell(userCell());

        contactSelector.setCellFactory(list -> userCell());
        contactSelector.setButtonCell(userCell());

        conversationList.setCellFactory(list -> new ListCell<>() {

            @Override
            protected void updateItem(Conversation item, boolean empty) {
                super.updateItem(item, empty);

                setText(null);
                setGraphic(null);

                if (empty || item == null) return;

                StackPane avatar = Avatars.create(item.getTitle(), "avatar-md");

                Label name = new Label(item.getTitle());
                name.getStyleClass().add("conversation-name");
                name.setMaxWidth(170);
                name.setEllipsisString("…");

                String timestamp = item.getUpdatedAt() != null
                        ? item.getUpdatedAt().format(TIME_FORMAT)
                        : "New conversation";
                Label meta = new Label(timestamp);
                meta.getStyleClass().add("conversation-meta");

                VBox body = new VBox(3, name, meta);
                body.getStyleClass().add("conversation-body");
                HBox.setHgrow(body, Priority.ALWAYS);

                HBox cell = new HBox(11, avatar, body);
                cell.setAlignment(Pos.CENTER_LEFT);
                cell.getStyleClass().add("conversation-cell");
                setGraphic(cell);
            }
        });

        messageList.setCellFactory(list -> new ListCell<>() {

            @Override
            protected void updateItem(Message message, boolean empty) {
                super.updateItem(message, empty);

                setText(null);
                setGraphic(null);

                if (empty || message == null) return;

                boolean own = session.getCurrentUser() != null
                        && message.getSenderId() == session.getCurrentUser().getId();
                String time = message.getSentAt() == null ? "" : message.getSentAt().format(TIME_FORMAT);
                String metaText;
                if (own) {
                    String status = switch (message.getStatus() == null ? com.whatsapp.model.MessageStatus.SENT : message.getStatus()) {
                        case SENT -> "Sent";
                        case DELIVERED -> "Delivered";
                        case READ -> "Read";
                    };
                    metaText = time.isEmpty() ? "You" : time + " · " + status;
                } else {
                    metaText = time.isEmpty() ? message.getSenderName() : message.getSenderName() + " · " + time;
                }
                Label author = new Label(metaText);
                author.getStyleClass().add("message-author");

                // Message content displayed in a non-editable TextArea.
                TextArea content = new TextArea(message.getContent());

                content.setEditable(false);
                content.setFocusTraversable(false);
                content.setWrapText(true);
                content.setPrefRowCount(1);

                content.getStyleClass().add("message-text-area");

                VBox bubble = new VBox(4, author, content);

                bubble.getStyleClass().addAll(
                        "message-bubble",
                        own ? "own-message" : "received-message"
                );

                HBox row = new HBox(bubble);

                row.getStyleClass().addAll(
                        "message-row",
                        own ? "own-row" : "received-row"
                );

                double maxBubbleWidth = Math.max(
                        220,
                        messageList.getWidth() * BUBBLE_WIDTH_RATIO
                );

                layoutMessageContent(
                        content,
                        message.getContent(),
                        maxBubbleWidth - 28
                );

                Platform.runLater(() -> {
                    if (getGraphic() == row && messageList.getWidth() > 0) {

                        layoutMessageContent(
                                content,
                                message.getContent(),
                                messageList.getWidth() * BUBBLE_WIDTH_RATIO - 28
                        );
                    }
                });

                setGraphic(row);
            }
        });

        conversationList.setPlaceholder(
                new Label("No conversations yet. Open a chat with a contact.")
        );

        messageList.setPlaceholder(
                new Label("Choose a conversation to see its messages.")
        );

        conversationList.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, value) -> selectConversation(value));

        contactSelector.valueProperty()
                .addListener((o, old, value) -> updateControls());

        userSelector.valueProperty()
                .addListener((o, old, value) -> updateControls());

        messageInput.textProperty()
                .addListener((o, old, value) -> updateControls());

        contactInput.textProperty().addListener((o, old, value) -> {
            clearContactError();
            updateControls();
        });

        messageInput.setOnKeyPressed(event -> {

            if (event.getCode() == KeyCode.ENTER
                    && event.isControlDown()
                    && !sendButton.isDisabled()) {

                sendMessage();
                event.consume();
            }
        });

        installScrollListener();

        client.addMessageListener(messageListener);
        client.addDisconnectListener(disconnectListener);

        updateConnectionStatus("Disconnected", "disconnected");

        connect();
    }

    // =========================================================
    // MESSAGE CONTENT LAYOUT
    // =========================================================

    private void layoutMessageContent(
            TextArea area,
            String text,
            double maxTextWidth) {

        double safeMax = Math.max(120, maxTextWidth);

        Text measure = new Text(text.isEmpty() ? " " : text);

        measure.setFont(Font.font("Segoe UI", 14));

        double naturalWidth = Math.min(
                safeMax,
                Math.ceil(measure.getLayoutBounds().getWidth()) + 16
        );

        double width = Math.max(72, naturalWidth);

        area.setPrefWidth(width);
        area.setMaxWidth(width);

        area.applyCss();

        Node contentNode = area.lookup(".content");

        if (contentNode instanceof Region region) {

            area.setPrefHeight(
                    Math.max(24, region.prefHeight(width) + 14)
            );

        } else {

            int estimatedLines = Math.max(
                    1,
                    (int) Math.ceil(
                            measure.getLayoutBounds().getWidth()
                                    / Math.max(1, width - 12)
                    )
            );

            area.setPrefHeight(estimatedLines * 20 + 12);
        }
    }

    // =========================================================
    // SCROLL MANAGEMENT
    // =========================================================

    private void installScrollListener() {

        if (messageList == null) {
            return;
        }

        messageList.applyCss();

        Node node = messageList.lookup(".scroll-bar:vertical");

        if (node instanceof ScrollBar bar) {

            verticalScrollBar = bar;

            verticalScrollBar.valueProperty().addListener(
                    (observable, oldValue, newValue) -> {

                        if (isNearBottom()) {
                            resetNewMessageIndicator();
                        }
                    }
            );

        } else if (scrollListenerRetries < 10) {

            scrollListenerRetries++;

            Platform.runLater(this::installScrollListener);
        }
    }

    private boolean isNearBottom() {

        if (verticalScrollBar == null) {
            return true;
        }

        double remaining = verticalScrollBar.getMax()
                - verticalScrollBar.getValue();

        return remaining <= Math.max(
                1,
                verticalScrollBar.getMax() * 0.03
        );
    }

    @FXML
    private void scrollToBottom() {

        scrollToLatest();

        Platform.runLater(() -> {

            if (verticalScrollBar != null) {
                verticalScrollBar.setValue(verticalScrollBar.getMax());
            }
        });
    }

    private void scrollToLatest() {

        if (!messageList.getItems().isEmpty()) {

            messageList.scrollTo(messageList.getItems().size() - 1);
        }

        resetNewMessageIndicator();
    }

    private void resetNewMessageIndicator() {

        pendingNewMessages = 0;

        scrollBottomButton.setVisible(false);
        scrollBottomButton.setManaged(false);
    }

    // =========================================================
    // USER CELLS
    // =========================================================

    private ListCell<User> userCell() {

        return new ListCell<>() {

            @Override
            protected void updateItem(User user, boolean empty) {

                super.updateItem(user, empty);

                setText(
                        empty || user == null
                                ? null
                                : user.getFullName()
                                + " (@"
                                + user.getUsername()
                                + ")"
                );
            }
        };
    }

    public void focusContactInput() {

        onFx(() -> {

            if (!contactInput.isDisabled()) {
                contactInput.requestFocus();
            }
        });
    }

    // =========================================================
    // CONNECTION
    // =========================================================

    @FXML
    private void toggleDevTools() {
        setDevToolsExpanded(!devToolsPanel.isVisible());
    }

    private void setDevToolsExpanded(boolean expanded) {
        devToolsPanel.setVisible(expanded);
        devToolsPanel.setManaged(expanded);
        devToolsChevron.setIconLiteral(expanded ? "mdi2c-chevron-down" : "mdi2c-chevron-right");
        devToolsToggle.setAccessibleText((expanded ? "Hide" : "Show") + " developer tools");
        if (expanded) FeedbackBanner.hide(feedbackBanner);
    }

    @FXML
    private void connect() {

        if (connecting) return;

        connecting = true;

        updateConnectionStatus(
                "Connecting to chat server…",
                "connecting"
        );

        dismissFeedback();
        updateControls();
        client.connect().thenCompose(ignored -> client.listUsers()).whenComplete((users, error) -> onFx(() -> {
            connecting = false;
            if (error != null) {
                updateConnectionStatus("Chat server unavailable", "disconnected");
                showError(error);
            } else {
                userSelector.getItems().setAll(users);
                userSelector.getSelectionModel().selectFirst();
                User current = session.getCurrentUser();
                if (current != null) {
                    setDevToolsExpanded(false);
                    updateConnectionStatus("Connected as @" + current.getUsername(), "connected");
                    refresh();
                } else {
                    setDevToolsExpanded(true);
                    updateConnectionStatus("Connected · select a development user", "connected");
                    showFeedback(users.isEmpty()
                            ? "No users in the database. Create an account first, then refresh."
                            : "Choose an account in Developer tools to use this chat window.", FeedbackBanner.Type.INFO);
                }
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
                setDevToolsExpanded(false);
                updateConnectionStatus("Connected as @" + user.getUsername(), "connected");
                showFeedback("Add an existing contact by username or phone number to start chatting.", FeedbackBanner.Type.INFO);
                refresh();
            }
            updateControls();
        }));
    }

    // =========================================================
    // REFRESH
    // =========================================================

    @FXML
    private void refresh() {

        if (!client.isConnected()) {
            connect();
            return;
        }

        if (session.getCurrentUser() == null) {
            setDevToolsExpanded(true);
            complete(client.listUsers(), users -> {

                userSelector.getItems().setAll(users);
                userSelector.getSelectionModel().selectFirst();
                showFeedback(users.isEmpty() ? "No existing users found in the database." : "Choose an existing user in Developer tools.",
                        FeedbackBanner.Type.INFO);
                updateControls();
            });

            return;
        }

        loadContacts();
        loadConversations(0);

        if (activeConversation != null) {
            loadHistory(activeConversation);
        }
    }

    private void loadContacts() {

        complete(client.listContacts(), contacts -> {

            contactSelector.getItems().setAll(contacts);
            contactSelector.getSelectionModel().selectFirst();

            updateControls();
        });
    }

    // =========================================================
    // CONTACT MANAGEMENT
    // =========================================================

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
                showFeedback("Added " + contact.getFullName() + " to your contacts.", FeedbackBanner.Type.SUCCESS);
                loadContacts();
            }
            updateControls();
        }));
    }
// ======================================
// MEDIA FILE SELECTION
// ======================================

    @FXML
    private void selectImage() {
        openFileChooser(
                "Select an image",
                "Images",
                "*.png", "*.jpg", "*.jpeg", "*.gif", "*.webp"
        );
    }

    @FXML
    private void selectVideo() {
        openFileChooser(
                "Select a video",
                "Videos",
                "*.mp4", "*.avi", "*.mov", "*.mkv"
        );
    }

    @FXML
    private void selectDocument() {
        openFileChooser(
                "Select a document",
                "Documents",
                "*.pdf", "*.doc", "*.docx",
                "*.txt", "*.xlsx", "*.pptx"
        );
    }

// ======================================
// COMMON FILE CHOOSER
// ======================================

    private void openFileChooser(
            String title,
            String filterName,
            String... extensions) {

        FileChooser fileChooser = new FileChooser();

        fileChooser.setTitle(title);

        fileChooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(
                        filterName,
                        extensions
                )
        );

        Window window = null;

        if (messageInput != null && messageInput.getScene() != null) {
            window = messageInput.getScene().getWindow();
        }

        File file = fileChooser.showOpenDialog(window);

        if (file != null) {
            displaySelectedFile(file);
        }
    }

// ======================================
// DISPLAY SELECTED FILE
// ======================================

    private void displaySelectedFile(File file) {

        selectedFile = file;

        clearPreviewPlayer();

        attachmentPreview.getChildren().clear();

        String name = file.getName().toLowerCase();

        if (name.matches(".*\\.(png|jpg|jpeg|gif|webp)$")) {
            showImagePreview(file);

        } else if (name.matches(".*\\.(mp4|avi|mov|mkv)$")) {
            showVideoPreview(file);

        } else {
            showDocumentPreview(file);
        }

        Label badge = new Label("Preview only");
        badge.getStyleClass().add("preview-badge");

        Label hint = new Label("Media sending isn't available yet — only text messages are sent.");
        hint.getStyleClass().add("preview-hint");
        hint.setWrapText(true);
        hint.setMaxWidth(230);

        VBox meta = new VBox(6, badge, hint);
        meta.getStyleClass().add("attachment-preview-meta");
        HBox.setHgrow(meta, Priority.ALWAYS);

        attachmentPreview.getChildren().addAll(meta, createRemoveAttachmentButton());
        attachmentPreview.setVisible(true);
        attachmentPreview.setManaged(true);
    }

    private Button createRemoveAttachmentButton() {
        Button removeButton = new Button();
        removeButton.setGraphic(new FontIcon("mdi2c-close"));
        removeButton.getStyleClass().add("preview-remove-button");
        removeButton.setAccessibleText("Remove attachment preview");
        removeButton.setTooltip(new Tooltip("Remove attachment"));
        removeButton.setOnAction(event -> removeAttachment());
        return removeButton;
    }

// ======================================
// IMAGE PREVIEW
// ======================================

    private void showImagePreview(File file) {

        Image image = new Image(
                file.toURI().toString(),
                180,
                110,
                true,
                true
        );

        ImageView imageView = new ImageView(image);
        imageView.setFitWidth(180);
        imageView.setFitHeight(110);
        imageView.setPreserveRatio(true);

        StackPane preview = new StackPane(imageView);
        preview.getStyleClass().add("media-preview-frame");

        attachmentPreview.getChildren().add(preview);
    }

// ======================================
// VIDEO PREVIEW
// ======================================

    private void showVideoPreview(File file) {

        try {
            Media media = new Media(file.toURI().toString());

            previewMediaPlayer = new MediaPlayer(media);

            MediaView mediaView = new MediaView(previewMediaPlayer);
            mediaView.setFitWidth(180);
            mediaView.setFitHeight(110);
            mediaView.setPreserveRatio(true);

            Button playButton = new Button("▶");
            playButton.getStyleClass().add("video-play-button");
            playButton.setAccessibleText("Play or pause video preview");

            playButton.setOnAction(event -> {

                if (previewMediaPlayer == null) return;

                if (previewMediaPlayer.getStatus()
                        == MediaPlayer.Status.PLAYING) {

                    previewMediaPlayer.pause();
                    playButton.setText("▶");

                } else {
                    previewMediaPlayer.play();
                    playButton.setText("Ⅱ");
                }
            });

            StackPane preview = new StackPane(mediaView, playButton);
            preview.getStyleClass().add("media-preview-frame");

            attachmentPreview.getChildren().add(preview);

        } catch (Exception e) {

            showFeedback("Cannot preview this video format.", FeedbackBanner.Type.ERROR);
            showDocumentPreview(file);
        }
    }

// ======================================
// DOCUMENT PREVIEW
// ======================================

    private void showDocumentPreview(File file) {

        FontIcon fileIcon = new FontIcon("mdi2f-file-document-outline");
        fileIcon.setIconSize(30);

        Label nameLabel = new Label(file.getName());
        nameLabel.setWrapText(true);
        nameLabel.setMaxWidth(190);

        double sizeInMB = file.length() / (1024.0 * 1024.0);

        Label sizeLabel = new Label(
                String.format("%.2f MB", sizeInMB)
        );
        sizeLabel.getStyleClass().add("muted-label");

        VBox details = new VBox(4, nameLabel, sizeLabel);

        HBox card = new HBox(10, fileIcon, details);
        card.setAlignment(Pos.CENTER_LEFT);
        card.getStyleClass().add("document-preview-card");

        attachmentPreview.getChildren().add(card);
    }

// ======================================
// CLEAR VIDEO PLAYER
// ======================================

    private void clearPreviewPlayer() {

        if (previewMediaPlayer != null) {
            previewMediaPlayer.stop();
            previewMediaPlayer.dispose();
            previewMediaPlayer = null;
        }
    }

// ======================================
// REMOVE ATTACHMENT
// ======================================

    @FXML
    private void removeAttachment() {

        selectedFile = null;

        clearPreviewPlayer();

        attachmentPreview.getChildren().clear();
        attachmentPreview.setVisible(false);
        attachmentPreview.setManaged(false);
    }

    private String validateContact(String identifier) {

        if (identifier.isEmpty()) {
            return "Enter a username or phone number.";
        }

        if (identifier.length() > 50) {
            return "Username or phone number can contain at most 50 characters.";
        }

        User current = session.getCurrentUser();

        if (current != null
                && (identifier.equals(current.getUsername())
                || identifier.equals(current.getPhoneNumber()))) {

            return "Choose another user as your contact.";
        }

        return null;
    }

    private void showContactError(String message) {

        contactErrorLabel.setText(message);

        contactErrorLabel.setVisible(true);
        contactErrorLabel.setManaged(true);

        if (!contactInput.getStyleClass().contains("error")) {
            contactInput.getStyleClass().add("error");
        }

        contactInput.requestFocus();
    }

    private void clearContactError() {

        contactErrorLabel.setText("");

        contactErrorLabel.setVisible(false);
        contactErrorLabel.setManaged(false);

        contactInput.getStyleClass().remove("error");
    }

    // =========================================================
    // CONVERSATIONS
    // =========================================================

    @FXML
    private void openChat() {

        User contact = contactSelector.getValue();

        if (contact == null) return;

        complete(
                client.openDirectConversation(contact.getId()),
                conversation -> loadConversations(conversation.getId())
        );
    }

    private void loadConversations(long requestedId) {

        complete(client.listConversations(), conversations -> {

            // Preserve the currently selected conversation.
            long selectedId = requestedId > 0
                    ? requestedId
                    : activeConversation == null
                    ? 0
                    : activeConversation.getId();

            updatingConversations = true;

            try {

                conversationList.getItems().setAll(conversations);

                conversations.stream()
                        .filter(item -> item.getId() == selectedId)
                        .findFirst()
                        .ifPresentOrElse(
                                item -> conversationList.getSelectionModel().select(item),
                                () -> conversationList.getSelectionModel().selectFirst()
                        );

            } finally {

                updatingConversations = false;
            }

            selectConversation(
                    conversationList.getSelectionModel().getSelectedItem()
            );
        });
    }

    private void selectConversation(Conversation conversation) {

        if (updatingConversations) return;
        if (conversation == null) {
            activeConversation = null;
            conversationTitle.setText("Messages");
            conversationSubtitle.setText("Select a conversation to start messaging");
            removeAttachment();
            updateControls();
            return;
        }
        if (activeConversation != null && activeConversation.getId() == conversation.getId()) return;
        activeConversation = conversation;

        conversationTitle.setText(conversation.getTitle());
        conversationSubtitle.setText("Direct conversation · Ctrl+Enter to send");
        messageList.getItems().clear();
        messageInput.clear();
        removeAttachment();
        resetNewMessageIndicator();
        updateControls();

        loadHistory(conversation);
    }

    private void loadHistory(Conversation conversation) {

        long request = ++historyRequest;

        complete(
                client.listMessages(conversation.getId()),
                messages -> {

                    if (request != historyRequest
                            || activeConversation == null
                            || activeConversation.getId() != conversation.getId()) {

                        return;
                    }

                    // Preserve events that arrived while history was loading.
                    TreeMap<Long, Message> merged = new TreeMap<>();

                    messageList.getItems().forEach(
                            message -> merged.put(message.getId(), message)
                    );

                    messages.forEach(
                            message -> merged.put(message.getId(), message)
                    );

                    messageList.getItems().setAll(merged.values());

                    scrollToLatest();

                    client.markRead(conversation.getId());
                }
        );
    }

    // =========================================================
    // SEND MESSAGE
    // =========================================================

    @FXML
    private void sendMessage() {
        if (activeConversation == null || sending) return;
        if (messageInput.getText().isBlank()) {
            if (selectedFile != null) {
                showFeedback("Attachments are preview-only right now. Type a text message to send.", FeedbackBanner.Type.INFO);
            }
            return;
        }
        String content = messageInput.getText();

        if (content.length() > 10000) {
            showFeedback("Messages can contain at most 10,000 characters.", FeedbackBanner.Type.ERROR);
            return;
        }
        boolean hadAttachment = selectedFile != null;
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
                if (hadAttachment) {
                    showFeedback("Text message sent. The attachment was not sent because media upload is unavailable.",
                            FeedbackBanner.Type.INFO);
                } else {
                    showFeedback("Message saved and sent.", FeedbackBanner.Type.SUCCESS);
                }
            }
            updateControls();
        }));
    }

    // =========================================================
    // RECEIVE MESSAGE
    // =========================================================

    private void receiveMessage(Message message) {

        if (session.getCurrentUser() == null) return;

        if (activeConversation != null
                && activeConversation.getId() == message.getConversationId()) {

            if (message.getSenderId()
                    != session.getCurrentUser().getId()) {

                client.markRead(message.getConversationId());
            }

            if (messageList.getItems().stream()
                    .noneMatch(existing -> existing.getId() == message.getId())) {

                boolean atBottom = isNearBottom();

                messageList.getItems().add(message);

                messageList.getItems().sort(
                        Comparator.comparingLong(Message::getId)
                );

                if (atBottom) {

                    scrollToLatest();

                } else {

                    pendingNewMessages++;

                    scrollBottomButton.setText(
                            pendingNewMessages == 1
                                    ? "1 new message"
                                    : pendingNewMessages + " new messages"
                    );

                    scrollBottomButton.setVisible(true);
                    scrollBottomButton.setManaged(true);
                }
            }
        }

        loadConversations(0);
    }

    // =========================================================
    // DISCONNECTION
    // =========================================================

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
        conversationSubtitle.setText("Select a conversation to start messaging");
        removeAttachment();
        clearContactError();
        resetNewMessageIndicator();

        updateConnectionStatus("Disconnected", "disconnected");
        showFeedback(reason + " Use Connect to try again.", FeedbackBanner.Type.ERROR);
        updateControls();
    }

    // =========================================================
    // CONNECTION STATUS
    // =========================================================

    private void updateConnectionStatus(String text, String stateClass) {

        connectionLabel.setText(text);

        statusDot.getStyleClass().setAll(
                "status-dot",
                stateClass
        );
    }

    private void showFeedback(String message, FeedbackBanner.Type type) {
        feedbackTimer.stop();
        FeedbackBanner.show(feedbackBanner, feedbackIcon, feedbackLabel, type, message);
        if (type != FeedbackBanner.Type.ERROR) feedbackTimer.playFromStart();
    }

    @FXML
    private void dismissFeedback() {

        feedbackTimer.stop();
        FeedbackBanner.hide(feedbackBanner);
    }

    // =========================================================
    // UPDATE CONTROLS
    // =========================================================

    private void updateControls() {

        boolean connected = client.isConnected();

        boolean selected = connected
                && session.getCurrentUser() != null;

        connectButton.setDisable(connecting || connected);

        refreshButton.setDisable(!connected || selectingUser);

        userSelector.setDisable(
                !connected || selected || selectingUser
        );

        useUserButton.setDisable(
                !connected
                        || selected
                        || selectingUser
                        || userSelector.getValue() == null
        );

        contactSelector.setDisable(!selected);
        contactInput.setDisable(!selected);
        addContactButton.setDisable(!selected || contactInput.getText().isBlank());
        openChatButton.setDisable(!selected || contactSelector.getValue() == null);
        attachMenuButton.setDisable(!selected || activeConversation == null);
        messageInput.setDisable(!selected || activeConversation == null || sending);
        sendButton.setDisable(!selected || activeConversation == null || sending || messageInput.getText().isBlank());
    }

    // =========================================================
    // ASYNC OPERATIONS
    // =========================================================

    private <T> void complete(
            CompletableFuture<T> future,
            Consumer<T> action) {

        future.whenComplete((value, error) -> onFx(() -> {

            if (error != null) {

                showError(error);

            } else {

                action.accept(value);
            }
        }));
    }

    private void showError(Throwable error) {

        Throwable cause = rootCause(error);
        showFeedback(cause.getMessage() == null ? "The request could not be completed." : cause.getMessage(),
                FeedbackBanner.Type.ERROR);
    }

    private Throwable rootCause(Throwable error) {

        while (error.getCause() != null) {
            error = error.getCause();
        }

        return error;
    }

    private void onFx(Runnable action) {

        Platform.runLater(() -> {

            if (!closed) {
                action.run();
            }
        });
    }

    // =========================================================
    // CLOSE
    // =========================================================

    @Override
    public void close() {

        closed = true;

        feedbackTimer.stop();

        clearPreviewPlayer();

        client.removeMessageListener(messageListener);
        client.removeDisconnectListener(disconnectListener);
    }
}