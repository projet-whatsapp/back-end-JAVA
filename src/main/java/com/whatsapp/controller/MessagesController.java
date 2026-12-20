package com.whatsapp.controller;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.event.ActionEvent;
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
import com.whatsapp.model.FileType;
import com.whatsapp.model.Attachment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.scene.control.ScrollPane;

public class MessagesController implements AutoCloseable {
    private static final double BUBBLE_WIDTH_RATIO = 0.72;
    private static final double NEAR_BOTTOM_THRESHOLD = 24;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("dd MMM HH:mm");
    private final Map<String, File> downloadedMedia = new ConcurrentHashMap<>();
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
    @FXML private HBox attachmentPreview;


    private File selectedFile;
    private MediaPlayer previewMediaPlayer;
    private final ChatSession session = ChatSession.getInstance();
    private final ChatClient client = session.getClient();
    private final Consumer<Message> messageListener = message -> onFx(() -> receiveMessage(message));
    private final Consumer<String> disconnectListener = reason -> onFx(() -> disconnected(reason));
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
                String status = own && message.getStatus() != null ? " · " + message.getStatus() : "";
                Label author = new Label((own ? "You" : message.getSenderName()) + " · " + time + status);
                author.getStyleClass().add("message-author");

                String text = message.getContent() == null ? "" : message.getContent();

                Attachment attachment = message.getAttachment();

                Node messageContent;

                if (attachment != null) {
                    messageContent = createAttachmentContent(attachment);
                } else {
                    TextArea content = new TextArea(text);
                    content.setEditable(false);
                    content.setWrapText(true);
                    content.getStyleClass().add("message-text-area");

                    messageContent = content;
                }

                VBox bubble = new VBox(4, author, messageContent);
                bubble.getStyleClass().addAll("message-bubble", own ? "own-message" : "received-message");

                HBox row = new HBox(bubble);
                row.getStyleClass().addAll("message-row", own ? "own-row" : "received-row");

                if (attachment == null && messageContent instanceof TextArea content) {
                    double maxBubbleWidth = Math.max(
                            220, messageList.getWidth() * BUBBLE_WIDTH_RATIO
                    );

                    layoutMessageContent(content, text, maxBubbleWidth - 28);

                    Platform.runLater(() -> {
                        if (getGraphic() == row && messageList.getWidth() > 0) {
                            layoutMessageContent(
                                    content,
                                    text,
                                    messageList.getWidth() * BUBBLE_WIDTH_RATIO - 28
                            );
                        }
                    });
                }
                setGraphic(row);
            }
        });

        conversationList.setPlaceholder(new Label("No conversations yet. Open a chat with a contact."));
        messageList.setPlaceholder(new Label("Choose a conversation to see its messages."));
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

        installScrollListener();
        client.addMessageListener(messageListener);
        client.addDisconnectListener(disconnectListener);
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
            updateControls();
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

        attachmentPreview.setVisible(true);
        attachmentPreview.setManaged(true);
    }

// ======================================
// IMAGE PREVIEW
// ======================================

    private void showImagePreview(File file) {

        Image image = new Image(
                file.toURI().toString(),
                220,
                140,
                true,
                true
        );

        ImageView imageView = new ImageView(image);
        imageView.setFitWidth(220);
        imageView.setFitHeight(140);
        imageView.setPreserveRatio(true);

        Button removeButton = new Button("X");
        removeButton.getStyleClass().add("preview-remove-button");
        removeButton.setOnAction(event -> removeAttachment());

        StackPane preview = new StackPane(imageView, removeButton);
        preview.setAlignment(Pos.TOP_RIGHT);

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
            mediaView.setFitWidth(220);
            mediaView.setFitHeight(140);
            mediaView.setPreserveRatio(true);

            Button playButton = new Button("▶");
            playButton.getStyleClass().add("video-play-button");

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

            Button removeButton = new Button("X");
            removeButton.getStyleClass().add("preview-remove-button");
            removeButton.setOnAction(event -> removeAttachment());

            StackPane preview = new StackPane(
                    mediaView,
                    playButton,
                    removeButton
            );

            preview.setAlignment(Pos.CENTER);
            StackPane.setAlignment(removeButton, Pos.TOP_RIGHT);

            attachmentPreview.getChildren().add(preview);

        } catch (Exception e) {

            showFeedback("Cannot preview this video format.", FeedbackType.ERROR);
            showDocumentPreview(file);
        }
    }

// ======================================
// DOCUMENT PREVIEW
// ======================================

    private void showDocumentPreview(File file) {

        FontIcon fileIcon = new FontIcon("mdi2f-file-document-outline");
        fileIcon.setIconSize(32);

        Label nameLabel = new Label(file.getName());
        nameLabel.setWrapText(true);
        nameLabel.setMaxWidth(220);

        double sizeInMB = file.length() / (1024.0 * 1024.0);

        Label sizeLabel = new Label(
                String.format("%.2f MB", sizeInMB)
        );

        VBox details = new VBox(4, nameLabel, sizeLabel);

        Button removeButton = new Button("X");
        removeButton.getStyleClass().add("preview-remove-button");
        removeButton.setOnAction(event -> removeAttachment());

        HBox card = new HBox(12, fileIcon, details, removeButton);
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
        updateControls();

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
        complete(client.openDirectConversation(contact.getId()), conversation -> loadConversations(conversation.getId()));
    }

    private void loadConversations(long requestedId) {
        complete(client.listConversations(), conversations -> {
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
    }

    private void loadHistory(Conversation conversation) {
        long request = ++historyRequest;
        complete(client.listMessages(conversation.getId()), messages -> {
            if (request != historyRequest || activeConversation == null
                    || activeConversation.getId() != conversation.getId()) return;
            TreeMap<Long, Message> merged = new TreeMap<>();
            messageList.getItems().forEach(message -> merged.put(message.getId(), message));
            messages.forEach(message -> merged.put(message.getId(), message));
            messageList.getItems().setAll(merged.values());

            scrollToLatest();
            client.markRead(conversation.getId());
        });
    }

    @FXML
    private void sendMessage() {
        if (activeConversation == null || sending) return;

        // Ila kayn fichier, nsiftouh
        if (selectedFile != null) {
            File file = selectedFile;

            String name = file.getName().toLowerCase();
            FileType fileType;

            if (name.matches(".*\\.(png|jpg|jpeg|gif|webp)$")) {
                fileType = FileType.IMAGE;
            } else if (name.matches(".*\\.(mp4|avi|mov|mkv)$")) {
                fileType = FileType.VIDEO;
            } else {
                fileType = FileType.FILE;
            }

            long conversationId = activeConversation.getId();

            sending = true;
            updateControls();

            client.sendAttachment(conversationId, file, fileType)
                    .whenComplete((message, error) -> onFx(() -> {
                        sending = false;

                        if (error != null) {
                            showError(error);
                        } else {
                            removeAttachment();
                            receiveMessage(message);
                            showFeedback("File sent successfully.", FeedbackType.SUCCESS);
                        }

                        updateControls();
                    }));

            return;
        }

        // Ila ma kaynch fichier, nsifto texte
        if (messageInput.getText().isBlank()) return;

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

            if (error != null) {
                showError(error);
            } else {
                if (activeConversation != null
                        && activeConversation.getId() == conversationId
                        && messageInput.getText().equals(content)) {
                    messageInput.clear();
                }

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
                client.markRead(message.getConversationId());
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
        sendButton.setDisable(!selected || activeConversation == null || sending
                || (messageInput.getText().isBlank() && selectedFile == null));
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

    private Node createAttachmentContent(Attachment attachment) {
        VBox container = new VBox(8);
        container.setStyle(
                "-fx-background-color: white; -fx-background-radius: 10;"
                        + "-fx-padding: 10;"
        );

        Label fileName = new Label(attachment.getFileName());
        fileName.setWrapText(true);
        fileName.setStyle("-fx-text-fill: #222; -fx-font-weight: bold;");

        Button downloadButton = new Button("Download");

        downloadButton.setOnAction(event -> {
            FileChooser chooser = new FileChooser();
            chooser.setInitialFileName(attachment.getFileName());

            File destination = chooser.showSaveDialog(
                    messageList.getScene().getWindow()
            );

            if (destination == null) return;

            client.downloadAttachment(
                    attachment.getStoredName(), destination
            ).exceptionally(ex -> {
                Platform.runLater(() -> showError(ex));
                return null;
            });
        });

        FileType type = attachment.getFileType();

        // Document: white card + filename + Download
        if (type == FileType.FILE) {
            container.getChildren().addAll(fileName, downloadButton);
            return container;
        }

        // Image and video: download automatically for preview
        String storedName = attachment.getStoredName();

        if (storedName == null || storedName.isBlank()) {
            container.getChildren().addAll(
                    fileName, new Label("Media unavailable")
            );
            return container;
        }

        File cachedFile = downloadedMedia.get(storedName);

        if (cachedFile != null && cachedFile.exists()) {
            displayDownloadedMedia(
                    container, attachment, cachedFile, downloadButton
            );
            return container;
        }

        Label loading = new Label("Loading media...");
        container.getChildren().addAll(fileName, loading, downloadButton);

        try {
            Path cacheDirectory = Path.of(
                    System.getProperty("java.io.tmpdir"),
                    "whatsapp-media"
            );

            Files.createDirectories(cacheDirectory);

            File destination = cacheDirectory.resolve(storedName).toFile();

            client.downloadAttachment(storedName, destination)
                    .whenComplete((file, error) -> Platform.runLater(() -> {
                        if (closed) return;

                        container.getChildren().remove(loading);

                        if (error != null) {
                            container.getChildren().add(
                                    new Label("Media download failed")
                            );
                            return;
                        }

                        downloadedMedia.put(storedName, file);

                        displayDownloadedMedia(
                                container, attachment, file, downloadButton
                        );
                    }));

        } catch (Exception ex) {
            container.getChildren().remove(loading);
            container.getChildren().add(
                    new Label("Cannot load media")
            );
        }

        return container;
    }

    private void displayDownloadedMedia(
            VBox container,
            Attachment attachment,
            File file,
            Button downloadButton) {

        if (attachment.getFileType() == FileType.IMAGE) {
            Image image = new Image(file.toURI().toString());

            ImageView imageView = new ImageView(image);
            imageView.setPreserveRatio(true);
            imageView.setFitWidth(220);
            imageView.setFitHeight(170);

            // One click opens the image
            imageView.setOnMouseClicked(event ->
                    openMediaWindow(attachment.getFileName(), imageView, null)
            );

            container.getChildren().addAll(imageView, downloadButton);

        } else if (attachment.getFileType() == FileType.VIDEO) {
            Media media = new Media(file.toURI().toString());
            MediaPlayer player = new MediaPlayer(media);

            MediaView video = new MediaView(player);
            video.setFitWidth(220);
            video.setFitHeight(150);
            video.setPreserveRatio(true);

            // One click opens the video
            video.setOnMouseClicked(event ->
                    openMediaWindow(attachment.getFileName(), null, file)
            );

            container.getChildren().addAll(video, downloadButton);
        }
    }

    private void openMediaWindow(
            String title,
            ImageView imageView,
            File videoFile) {

        Stage stage = new Stage();
        stage.setTitle(title);

        Button closeButton = new Button("X");

        VBox content = new VBox(12);
        content.setAlignment(Pos.CENTER);
        content.setStyle(
                "-fx-background-color: #202020; -fx-padding: 15;"
        );

        if (imageView != null) {
            ImageView largeImage = new ImageView(imageView.getImage());
            largeImage.setPreserveRatio(true);
            largeImage.setFitWidth(650);
            largeImage.setFitHeight(450);

            closeButton.setOnAction(event -> stage.close());

            content.getChildren().addAll(closeButton, largeImage);

        } else if (videoFile != null) {
            MediaPlayer largePlayer = new MediaPlayer(
                    new Media(videoFile.toURI().toString())
            );

            MediaView largeVideo = new MediaView(largePlayer);
            largeVideo.setPreserveRatio(true);
            largeVideo.setFitWidth(650);
            largeVideo.setFitHeight(400);

            Button playButton = new Button("▶");
            playButton.setOnAction(event -> largePlayer.play());

            Button pauseButton = new Button("⏸");
            pauseButton.setOnAction(event -> largePlayer.pause());

            closeButton.setOnAction(event -> {
                largePlayer.stop();
                largePlayer.dispose();
                stage.close();
            });

            HBox controls = new HBox(15, playButton, pauseButton);
            controls.setAlignment(Pos.CENTER);

            content.getChildren().addAll(
                    closeButton, largeVideo, controls
            );
        }

        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        scrollPane.setFitToHeight(true);

        stage.setScene(new Scene(scrollPane, 720, 540));
        stage.setOnCloseRequest(event -> {
            if (videoFile != null) {
                // Stop video when window is closed
            }
        });
        stage.show();
    }


    @Override
    public void close() {
        closed = true;
        feedbackTimer.stop();

        clearPreviewPlayer();

        client.removeMessageListener(messageListener);
        client.removeDisconnectListener(disconnectListener);
    }
}