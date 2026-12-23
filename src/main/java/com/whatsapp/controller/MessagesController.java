package com.whatsapp.controller;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.ui.Avatars;
import com.whatsapp.ui.ChatSession;
import com.whatsapp.ui.FeedbackBanner;
import com.whatsapp.ui.VoiceMessageView;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.scene.media.MediaView;
import javafx.scene.layout.BorderPane;
import com.whatsapp.ui.MessageBubble;
import com.whatsapp.ui.Motion;
import javafx.collections.ListChangeListener;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import org.kordamp.ikonli.javafx.FontIcon;
import com.google.gson.JsonElement;
import com.whatsapp.model.MessageStatus;
import com.whatsapp.protocol.Protocol.Envelope;
import javafx.scene.Scene;
import javafx.scene.input.MouseEvent;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;

import java.io.File;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import com.whatsapp.model.FileType;
import com.whatsapp.model.Attachment;
public class MessagesController implements AutoCloseable {

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM HH:mm");

    /** Recording stops by itself after 3 minutes (the server refuses anything longer). */
    private static final int MAX_VOICE_SECONDS = 180;

    /** 44-byte WAV header + about 0.25 s of 16 kHz / 16-bit / mono audio. */
    private static final long MIN_VOICE_BYTES = 44 + 8_000;

    @FXML private ComboBox<User> userSelector;
    @FXML private ListView<User> contactSelector;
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

    @FXML private Button scrollBottomButton, dismissFeedbackButton;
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
    @FXML private Button voiceButton;

    @FXML private MenuButton attachMenuButton;
    @FXML private HBox attachmentPreview;

    @FXML private BorderPane workspace;
    @FXML private VBox chats, details, identity, contactBox, settingsBox;
    @FXML private StackPane shade, peerAvatar;
    @FXML private HBox findBar;
    @FXML private TextField search, query, contactSearch;
    @FXML private Label sheetTitle, matches, chatCount;
    private List<User> contacts = List.of();
    private boolean addingContact, openingChat;
    private long accountGeneration;
    @FXML private VBox sections;
    @FXML private HBox filters;
    @FXML private Label detailsTitle, recentLabel;
    private final java.util.Set<Long> favorites = new java.util.HashSet<>();
    private final java.util.Set<Long> pinned = new java.util.HashSet<>();
    private String filter = "All";
    private long listRequest, pendingOpen;
    private Consumer<Conversation> groupManager;
    void setGroupManager(Consumer<Conversation> manager) { groupManager = manager; }
    void showConversation(long id) { useFilter("All"); loadConversations(id); }
    @FXML private Button audio, video, find, info, retry, clearSearch, emoji;
    @FXML private CheckBox dark, enterSend;
    private Scene hookedScene;
    private List<Conversation> allChats = List.of();
    private final Map<Long, User> peers = new HashMap<>();
    private final Map<Long, String> previews = new HashMap<>();
    private BiConsumer<User, String> callHandler;
    private BiConsumer<Conversation, String> groupCall;
    void setGroupCall(BiConsumer<Conversation, String> action) { groupCall = action; }
    private final javafx.beans.value.ChangeListener<User> accountListener = (o, old, user) -> {
        if (old != null && (user == null || old.getId() != user.getId())) resetWorkspace();
    };

    private File selectedFile;

    /** Recording waiting to be sent (or being recorded). Deleted when removed or sent. */
    private File recordedAudioFile;

    private MediaPlayer previewMediaPlayer;

    /** SCRUM-20: lets the user listen to the recording before sending it. */
    private VoiceMessageView previewVoiceView;

    // Voice recording
    private TargetDataLine recordingLine;
    private Thread recordingThread;
    private boolean recording = false;
    private Timeline recordingClock;
    private long recordingStartedAt;

    private final PauseTransition recordingLimit =
            new PauseTransition(Duration.seconds(MAX_VOICE_SECONDS));

    /** One player per voice message, kept while its conversation is displayed. */
    private final Map<Long, VoiceMessageView> voiceViews = new HashMap<>();

    private final ChatSession session = ChatSession.getInstance();
    private final ChatClient client = session.getClient();
    private final Map<String, CompletableFuture<File>> mediaPreviewCache = new HashMap<>();
    private final Consumer<Message> messageListener =
            message -> onFx(() -> receiveMessage(message));

    private final Consumer<String> disconnectListener =
            reason -> onFx(() -> disconnected(reason));


    private final Consumer<Envelope> eventListener =
            event -> onFx(() -> handleEvent(event.type(), event.payload()));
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
    private long openedConversationId;
    private boolean windowFocused;
    private long lastViewingSent = -1;
    // =========================================================
    // INITIALIZE
    // =========================================================

    @FXML
    private void initialize() {

        feedbackTimer.setOnFinished(event -> dismissFeedback());

        recordingLimit.setOnFinished(event -> {
            if (recording) {
                stopVoiceRecording(true);
            }
        });

        userSelector.setCellFactory(list -> userCell());
        userSelector.setButtonCell(userCell());

        contactSelector.setCellFactory(list -> userCell());

        conversationList.setCellFactory(list -> new ListCell<>() {

            @Override
            protected void updateItem(Conversation item, boolean empty) {
                super.updateItem(item, empty);

                setText(null);
                setGraphic(null);

                setContextMenu(null);
                if (empty || item == null) return;

                StackPane avatar = avatar(item, "avatar-md");
                setContextMenu(chatMenu(item));

                Label name = new Label(item.getTitle());
                name.getStyleClass().add("conversation-name");

                name.setEllipsisString("…");

                String timestamp = item.getUpdatedAt() != null
                        ? item.getUpdatedAt().format(TIME_FORMAT)
                        : "New conversation";

                Label meta = new Label(timestamp);
                meta.getStyleClass().add("conversation-meta");

                name.setMinWidth(0);
                name.setMaxWidth(Double.MAX_VALUE);
                HBox.setHgrow(name, Priority.ALWAYS);
                meta.setMinWidth(Region.USE_PREF_SIZE);
                HBox top = new HBox(6, name, meta);
                top.setAlignment(Pos.CENTER_LEFT);
                Message last = item.getLatest();
                Label preview = new Label(last == null ? previews.getOrDefault(item.getId(),
                        item.isGroup() ? memberCount(item) : "") : preview(item, last));
                if (last != null && (last.getAttachment() != null || last.isVoice())) {
                    preview.setGraphic(new FontIcon(last.isVoice() ? "mdi2m-microphone-outline" :
                            switch (last.getAttachment().getFileType()) {
                                case IMAGE -> "mdi2i-image-outline";
                                case VIDEO -> "mdi2v-video-outline";
                                default -> "mdi2f-file-outline";
                            }));
                }
                if (pinned.contains(item.getId())) name.setGraphic(new FontIcon("mdi2p-pin-outline"));
                else if (favorites.contains(item.getId())) name.setGraphic(new FontIcon("mdi2s-star-outline"));
                preview.getStyleClass().add("conversation-preview");
                preview.setMinWidth(0);
                VBox body = new VBox(3, top);
                HBox bottom = new HBox(4, preview);
                preview.setMaxWidth(Double.MAX_VALUE);
                HBox.setHgrow(preview, Priority.ALWAYS);
                if (item.getUnread() > 0) {
                    Label badge = new Label(Integer.toString(item.getUnread()));
                    badge.getStyleClass().add("count-badge");
                    bottom.getChildren().add(badge);
                }
                body.getChildren().add(bottom);
                body.setMinWidth(0);
                body.getStyleClass().add("conversation-body");

                HBox.setHgrow(body, Priority.ALWAYS);

                HBox cell = new HBox(11, avatar, body);
                cell.setAlignment(Pos.CENTER_LEFT);
                cell.getStyleClass().add("conversation-cell");

                cell.prefWidthProperty().bind(conversationList.widthProperty().subtract(26));
                if (filter.equals("All") && !pinned.isEmpty() && !pinned.contains(item.getId())
                        && getIndex() > 0 && pinned.contains(list.getItems().get(getIndex()-1).getId())) {
                    Label title = new Label("RECENT");
                    title.getStyleClass().add("eyebrow");
                    setGraphic(new VBox(8, title, cell));
                } else setGraphic(cell);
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
                Node media = message.isVoice() ? voiceViewFor(message)
                        : message.getAttachment() == null ? null : createAttachmentView(message.getAttachment());
                setGraphic(new MessageBubble(messageList, getIndex(), message, own, media,
                        session.getCurrentUser() != null && client.signedInAs(session.getCurrentUser().getId())
                                ? MessagesController.this::deleteMessage : null,
                        activeConversation != null && activeConversation.isGroup(),
                        message.getAttachment() == null || message.isVoice() ? null :
                                () -> download(message.getAttachment(), null)));
            }

            private Node createAttachmentView(Attachment attachment) {

                VBox card = new VBox(4);
                card.setMinWidth(0);
                Button downloadButton = new Button("", new FontIcon("mdi2d-download-outline"));
                downloadButton.getStyleClass().add("media-action");
                downloadButton.setAccessibleText("Download " + attachment.getFileName());
                downloadButton.setTooltip(new Tooltip(downloadButton.getAccessibleText()));
                if (attachment.getFileType() == FileType.IMAGE) {
                    ImageView imageView = new ImageView();
                    imageView.setPreserveRatio(true);
                    imageView.getStyleClass().add("media-image");
                    imageView.fitWidthProperty().bind(javafx.beans.binding.Bindings.min(300,
                            javafx.beans.binding.Bindings.max(60, messageList.widthProperty().multiply(.65).subtract(18))));
                    imageView.setFitHeight(245);
                    var mask = new javafx.scene.shape.Rectangle();
                    mask.setArcWidth(22);
                    mask.setArcHeight(22);
                    imageView.setClip(mask);
                    imageView.layoutBoundsProperty().addListener((o, before, bounds) -> {
                        mask.setWidth(bounds.getWidth());
                        mask.setHeight(bounds.getHeight());
                    });
                    Label loading = new Label("Loading image…");
                    StackPane frame = new StackPane(loading, downloadButton);
                    StackPane.setAlignment(downloadButton, Pos.TOP_RIGHT);
                    StackPane.setMargin(downloadButton, new Insets(5));
                    card.getChildren().add(frame);
                    getMediaPreviewFile(attachment).whenComplete((file, error) -> onFx(() -> {
                        if (error != null) {
                            loading.setText("No preview");
                            StackPane.setAlignment(loading, Pos.CENTER_LEFT);
                            frame.setPrefWidth(152);
                            return;
                        }
                        Image image = new Image(file.toURI().toString(), 900, 800, true, true, true);
                        image.errorProperty().addListener((o, old, failed) -> {
                            if (failed) loading.setText("No preview");
                        });
                        image.progressProperty().addListener(o -> {
                            if (image.getProgress() == 1 && !image.isError()) frame.getChildren().remove(loading);
                        });
                        imageView.setImage(image);
                        frame.getChildren().addFirst(imageView);
                        imageView.setCursor(javafx.scene.Cursor.HAND);
                        imageView.setOnMouseClicked(e -> {
                            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
                            Stage stage = new Stage();
                            ImageView large = new ImageView(image);
                            large.setPreserveRatio(true);
                            StackPane root = new StackPane(large);
                            large.fitWidthProperty().bind(root.widthProperty());
                            large.fitHeightProperty().bind(root.heightProperty());
                            stage.setTitle(attachment.getFileName());
                            stage.setScene(new Scene(root, 650, 500));
                            stage.show();
                        });
                    }));
                } else if (attachment.getFileType() == FileType.VIDEO) {

                    Label loading = new Label("Loading video...");
                    card.getChildren().add(loading);

                    getMediaPreviewFile(attachment).whenComplete((file, error) ->
                            onFx(() -> {

                                card.getChildren().remove(loading);

                                if (error != null) {
                                    card.getChildren().addAll(
                                            new Label("No preview"), downloadButton
                                    );
                                    return;
                                }

                                StackPane videoPreview = new StackPane();

                                Label playIcon = new Label("▶");
                                playIcon.getStyleClass().add("video-play");
                                Label videoText = new Label("VIDEO");
                                VBox previewContent = new VBox(5, playIcon, videoText);
                                previewContent.setAlignment(Pos.CENTER);

                                videoPreview.getChildren().add(previewContent);
                                videoPreview.setPrefSize(240, 140);
                                videoPreview.setMaxSize(240, 140);
                                videoPreview.getStyleClass().add("video-tile");
                                videoPreview.setOnMouseClicked(event -> {
                                    if (event.getButton() != javafx.scene.input.MouseButton.PRIMARY || downloadButton.isHover()) return;

                                    Media media = new Media(file.toURI().toString());
                                    MediaPlayer player = new MediaPlayer(media);

                                    MediaView mediaView = new MediaView(player);
                                    mediaView.setFitWidth(600);
                                    mediaView.setFitHeight(400);
                                    mediaView.setPreserveRatio(true);

                                    Button playButton = new Button("Play");
                                    Button pauseButton = new Button("Pause");

                                    playButton.setOnAction(e -> player.play());
                                    pauseButton.setOnAction(e -> player.pause());

                                    HBox controls = new HBox(10, playButton, pauseButton);
                                    controls.setAlignment(Pos.CENTER);

                                    VBox content = new VBox(12, mediaView, controls);
                                    content.setAlignment(Pos.CENTER);
                                    content.setPadding(new Insets(15));

                                    Stage stage = new Stage();
                                    stage.setTitle(attachment.getFileName());
                                    stage.setScene(new Scene(content, 680, 500));
                                    stage.setResizable(false);

                                    stage.setOnCloseRequest(e -> player.dispose());

                                    stage.show();
                                });

                                videoPreview.getChildren().add(downloadButton);
                                StackPane.setAlignment(downloadButton, Pos.TOP_RIGHT);
                                card.getChildren().add(videoPreview);
                            })
                    );
                }

                if (attachment.getFileType() != FileType.IMAGE && attachment.getFileType() != FileType.VIDEO) {
                    Label name = new Label(attachment.getFileName());
                    name.setTooltip(new Tooltip(name.getText()));
                    name.setMinWidth(0);
                    VBox file = new VBox(2, name);
                    file.setMinWidth(0);
                    if (attachment.getFileSize() != null) file.getChildren().add(new Label(formatFileSize(attachment.getFileSize())));
                    HBox line = new HBox(8, new FontIcon("mdi2f-file-outline"), file, downloadButton);
                    line.setAlignment(Pos.CENTER_LEFT);
                    card.getChildren().add(line);
                }
                downloadButton.setOnAction(event -> download(attachment, downloadButton));
                return card;
            }
        });

        configureWorkspace();

        conversationList.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> Platform.runLater(this::openActiveConversation));
        messageList.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> openActiveConversation());
        messageInput.focusedProperty().addListener((o, was, focused) -> { if (focused) openActiveConversation(); });
        conversationList.getSelectionModel()
                .selectedItemProperty()
                .addListener(
                        (o, old, value) -> selectConversation(value)
                );

        contactSelector.getSelectionModel().selectedItemProperty()
                .addListener((o, old, value) -> updateControls());

        userSelector.valueProperty()
                .addListener((o, old, value) -> updateControls());

        messageInput.textProperty()
                .addListener((o, old, value) -> updateControls());

        contactInput.textProperty().addListener((o, old, value) -> {
            clearContactError();
            updateControls();
        });

        messageInput.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {

            if (event.getCode() == KeyCode.ENTER && event.isShiftDown() && enterSend.isSelected()) {
                messageInput.replaceSelection("\n");
                event.consume();
            } else if (event.getCode() == KeyCode.ENTER
                    && (event.isControlDown() || enterSend.isSelected())
                    && !sendButton.isDisabled()) {

                sendMessage();
                event.consume();
            }
        });
        messageList.sceneProperty().addListener((o, oldScene, scene) -> {
            if (scene != null && oldScene != scene && scene != hookedScene) {
                hookedScene = scene;
                hookWindow(scene);
            }
            if (client.isConnected() && session.getCurrentUser() != null) syncViewing();
        });
        installScrollListener();

        client.addMessageListener(messageListener);
        client.addDisconnectListener(disconnectListener);
        client.addEventListener(eventListener);
        updateConnectionStatus("Disconnected", "disconnected");

        updateControls();

        connect();
    }

    private void download(Attachment attachment, Button downloadButton) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save attachment");
        chooser.setInitialFileName(attachment.getFileName());

        File destination = chooser.showSaveDialog(
                messageList.getScene().getWindow()
        );

        if (destination == null) return;

        if (downloadButton != null) {
            downloadButton.setDisable(true);
            downloadButton.setTooltip(new Tooltip("Downloading…"));
        }

        client.downloadAttachment(
                attachment.getStoredName(),
                destination
        ).whenComplete((result, error) -> onFx(() -> {

            if (downloadButton != null) {
                downloadButton.setDisable(false);
                downloadButton.setTooltip(new Tooltip(error == null ? "Download" : "Retry"));
            }

            if (error != null) {
                showError(error);
            } else {
                showFeedback(
                        "Attachment downloaded successfully.",
                        FeedbackBanner.Type.SUCCESS
                );
            }
        }));
    }

    private static void show(Node node, boolean visible) {
        node.setManaged(visible);
        node.setVisible(visible);
    }

    private void configureWorkspace() {
        session.currentUserProperty().addListener(accountListener);
        contactSelector.setPlaceholder(new Label("No matching contacts"));
        contactSelector.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) openChatButton.fire();
        });
        contactSelector.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) openChatButton.fire();
        });
        contactSearch.textProperty().addListener(o -> filterContacts());
        search.textProperty().addListener(o -> filterChats());
        clearSearch.visibleProperty().bind(search.textProperty().isNotEmpty());
        query.textProperty().addListener(o -> {
            messageList.getSelectionModel().clearSelection();
            findResult(0);
        });
        findBar.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) toggleFind();
        });
        for (Node node : findBar.getChildren()) {
            if (node instanceof Button b) b.setTooltip(new Tooltip(b.getAccessibleText()));
        }
        workspace.widthProperty().addListener(o -> layoutPanels());
        shade.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) hideSheet();
        });
        emoji.disableProperty().bind(messageInput.disabledProperty());
        Motion.pressFeedback(emoji, sendButton, voiceButton, info, audio, video, find);
        messageInput.setTooltip(new Tooltip("Ctrl+Enter to send"));
        clearSearch.setTooltip(new Tooltip("Clear search"));
        dismissFeedbackButton.setTooltip(new Tooltip("Dismiss notification"));
        sendButton.setTooltip(new Tooltip("Send message"));
        messageInput.textProperty().addListener(o -> resizeComposer());
        messageInput.widthProperty().addListener(o -> resizeComposer());
        messageList.getItems().addListener((ListChangeListener<Message>) change -> {
            if (activeConversation == null) return;
            while (change.next()) {
                for (Message removed : change.getRemoved()) {
                    if (removed.isVoice() && messageList.getItems().stream().noneMatch(it -> it.getId() == removed.getId())) {
                        VoiceMessageView player = voiceViews.remove(removed.getId());
                        if (player != null) player.dispose();
                    }
                }
            }
            var items = messageList.getItems();
            long id = activeConversation.getId();
            if (items.isEmpty()) previews.remove(id);
            else previews.put(id, summary(items.getLast()));
            conversationList.refresh();
            User me = session.getCurrentUser();
            if (!query.getText().isBlank()) findResult(0);
            if (me != null && !activeConversation.isGroup() && !peers.containsKey(id)) {
                items.stream().filter(msg -> msg.getSenderId() != me.getId()).findFirst().ifPresent(msg ->
                        userSelector.getItems().stream().filter(user -> user.getId() == msg.getSenderId())
                                .findFirst().ifPresent(user -> peers.put(id, user)));
            }
            updateIdentity();
        });
        for (String label : List.of("All", "Unread", "Groups", "Favorites")) {
            Button chip = new Button(label);
            chip.getStyleClass().add("filter-chip");
            chip.setTooltip(new Tooltip(label.equals("Favorites") ? "Favorites for this session" : label));
            chip.setOnAction(e -> useFilter(label));
            filters.getChildren().add(chip);
        }
        useFilter("All");
        messageInput.focusedProperty().addListener((o, old, focused) ->
                messageInput.getParent().pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("editing"), focused));
        attachMenuButton.setTooltip(new Tooltip("Attach a photo, video or document"));
        chatCount.textProperty().bind(javafx.beans.binding.Bindings.size(conversationList.getItems()).asString());
        filterChats();
        updateIdentity();
    }

    @FXML private void chooseEmoji() {
        ContextMenu picker = new ContextMenu();
        var grid = new javafx.scene.layout.GridPane();
        var symbols = List.of("😀", "😂", "😊", "😍", "😅", "😉", "😎", "😭", "👍", "👏", "🙏", "👋", "💙", "🎉", "✨", "🔥");
        for (int i = 0; i < symbols.size(); i++) {
            String symbol = symbols.get(i);
            Button choice = new Button(symbol);
            choice.getStyleClass().add("emoji-choice");
            choice.setAccessibleText(Character.getName(symbol.codePointAt(0)));
            choice.setOnAction(e -> {
                messageInput.replaceSelection(symbol);
                picker.hide();
                messageInput.requestFocus();
            });
            grid.add(choice, i % 4, i / 4);
        }
        picker.getItems().add(new CustomMenuItem(grid, false));
        picker.show(emoji, javafx.geometry.Side.TOP, 0, -8);
    }

    private void resizeComposer() {
        var text = new javafx.scene.text.Text(messageInput.getText() + " ");
        text.setFont(messageInput.getFont());
        text.setWrappingWidth(Math.max(120, messageInput.getWidth() - 36));
        messageInput.setPrefHeight(Math.clamp(text.getLayoutBounds().getHeight() + 20, 40, 112));
    }

    private void resetWorkspace() {
        historyRequest++;
        collapsed = narrowOpen = false;
        allChats = List.of();
        lastViewingSent = -1;
        query.clear();
        listRequest++;
        pendingOpen = 0;
        mediaPreviewCache.clear();
        peers.clear();
        favorites.clear();
        pinned.clear();
        useFilter("All");
        previews.clear();
        contactSelector.getItems().clear();
        accountGeneration++;
        addingContact = openingChat = false;
        contacts = List.of();
        search.clear();
        contactInput.clear();
        contactSearch.clear();
        messageInput.clear();
        hideSheet();
        selectConversation(null);
        filterChats();
    }

    private boolean collapsed, narrowOpen;
    private Timeline panelMotion;

    private void layoutPanels() {
        double width = workspace.getWidth();
        boolean wide = width >= 1050;
        if (wide) narrowOpen = false;
        boolean visible = activeConversation != null && (wide ? !collapsed : narrowOpen);
        show(chats, wide || !visible);
        chats.setPrefWidth(width < 940 ? 284 : 324);
        if (details.isVisible() != visible || panelMotion != null) setPanel(visible, false);
    }

    private void setPanel(boolean open, boolean animate) {
        if (panelMotion != null) panelMotion.stop();
        panelMotion = null;
        details.setClip(null);
        boolean wide = workspace.getWidth() >= 1050;
        show(chats, wide || !open);
        if (!animate || !wide || Motion.isReducedMotion() || workspace.getScene() == null
                || workspace.getScene().getWindow() == null) {
            show(details, open);
            details.setPrefWidth(292);
            if (open) updateIdentity();
            return;
        }
        if (!details.isVisible()) details.setPrefWidth(0);
        show(details, true);
        if (open) updateIdentity();
        var clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(details.widthProperty());
        clip.heightProperty().bind(details.heightProperty());
        details.setClip(clip);
        panelMotion = new Timeline(new KeyFrame(Duration.millis(190),
                new javafx.animation.KeyValue(details.prefWidthProperty(), open ? 292 : 0,
                        javafx.animation.Interpolator.EASE_BOTH)));
        panelMotion.setOnFinished(e -> {
            panelMotion = null;
            show(details, open);
            details.setClip(null);
        });
        panelMotion.play();
    }

    private static boolean contains(String value, String term) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(term.strip().toLowerCase(Locale.ROOT));
    }

    private void filterContacts() {
        contactSelector.getItems().setAll(contacts.stream()
                .filter(u -> contains(u.getFullName() + " @" + u.getUsername(), contactSearch.getText())).toList());
        if (contactSelector.getItems().size() == 1) contactSelector.getSelectionModel().selectFirst();
    }

    @FXML private void clearSearch() { search.clear(); }

    private void useFilter(String name) {
        filter = name;
        for (Node node : filters.getChildren()) {
            node.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), ((Button) node).getText().equals(name));
        }
        filterChats();
    }

    private ContextMenu chatMenu(Conversation chat) {
        var menu = new ContextMenu();
        long id = chat.getId();
        for (var entries : List.of(pinned, favorites)) {
            boolean pin = entries == pinned;
            MenuItem item = new MenuItem(entries.contains(id) ? (pin ? "Unpin" : "Remove favorite")
                    : (pin ? "Pin for this session" : "Favorite for this session"));
            item.setOnAction(e -> {
                if (!entries.remove(id)) entries.add(id);
                filterChats();
                conversationList.refresh();
            });
            menu.getItems().add(item);
        }
        MenuItem detailsItem = new MenuItem(chat.isGroup() ? "Group info" : "Contact info");
        detailsItem.setOnAction(e -> { conversationList.getSelectionModel().select(chat); openInfo(); });
        menu.getItems().add(detailsItem);
        return menu;
    }

    private void filterChats() {
        updatingConversations = true;
        try {
            String term = search.getText();
            var shown = allChats.stream().filter(chat -> contains(chat.getTitle(), term))
                    .filter(chat -> switch (filter) {
                        case "Unread" -> chat.getUnread() > 0;
                        case "Groups" -> chat.isGroup();
                        case "Favorites" -> favorites.contains(chat.getId());
                        default -> true;
                    }).sorted(Comparator.comparing(chat -> !pinned.contains(chat.getId()))).toList();
            recentLabel.setText(!filter.equals("All") ? filter.toUpperCase(Locale.ROOT) :
                    !shown.isEmpty() && pinned.contains(shown.getFirst().getId()) ? "PINNED" : "RECENT");
            conversationList.getItems().setAll(shown);
            if (activeConversation != null) shown.stream().filter(chat -> chat.getId() == activeConversation.getId())
                    .findFirst().ifPresent(conversationList.getSelectionModel()::select);

            boolean filtered = !filter.equals("All");
            Label hint = new Label(filtered ? "No matching chats" : term.isBlank() ? "No conversations yet" : "No matching chats");
            Button action = new Button(term.isBlank() ? "Start a chat" : "Clear search");
            action.getStyleClass().add("link-button");
            if (filtered) action.setText("Show all");
            action.setOnAction(e -> {
                if (filtered) { clearSearch(); useFilter("All"); }
                else if (term.isBlank()) focusContactInput();
                else clearSearch();
            });
            VBox placeholder = new VBox(8, new FontIcon("mdi2m-message-text-outline"), hint, action);
            placeholder.setAlignment(Pos.CENTER);
            conversationList.setPlaceholder(placeholder);
        } finally {
            updatingConversations = false;
        }
    }

    private void showSheet(boolean settings) {
        show(contactBox, !settings);
        show(settingsBox, settings);
        sheetTitle.setText(settings ? "Settings" : "New conversation");
        workspace.setDisable(true);
        show(shade, true);
        Motion.fadeIn(shade);
        if (settings) dark.requestFocus();
        else contactSearch.requestFocus();
        if (client.isConnected()) syncViewing();
    }

    void showSettings() { showSheet(true); }

    @FXML private void hideSheet() {
        show(shade, false);
        workspace.setDisable(false);
        if (client.isConnected() && session.getCurrentUser() != null) syncViewing();
    }

    @FXML private void switchTheme() {
        var classes = workspace.getScene().getRoot().getStyleClass();
        classes.remove("dark");
        if (dark.isSelected()) classes.add("dark");
    }

    @FXML private void toggleFind() {
        show(findBar, !findBar.isVisible());
        if (findBar.isVisible()) query.requestFocus();
        else query.clear();
    }

    static String summary(Message message) {
        if (message.isDeleted()) {
            var me = ChatSession.getInstance().getCurrentUser();
            return me != null && message.getSenderId() == me.getId() ? "You deleted this message." : "This message was deleted.";
        }
        if (message.isVoice()) return "Voice message";
        if (message.getAttachment() != null) return message.getAttachment().getFileName();
        return java.util.Objects.toString(message.getContent(), "").replace('\n', ' ');
    }

    private void locate(Message message) {
        messageList.getSelectionModel().select(message);
        messageList.scrollTo(message);
    }

    @FXML private void findNext() { findResult(1); }
    @FXML private void findPrevious() { findResult(-1); }

    private void findResult(int direction) {
        matches.setText("");
        if (query.getText().isBlank()) return;
        var hits = messageList.getItems().stream().filter(msg -> contains(summary(msg), query.getText())
                || contains(msg.getContent(), query.getText())).toList();
        if (hits.isEmpty()) {
            matches.setText("No matches");
            return;
        }
        int current = hits.indexOf(messageList.getSelectionModel().getSelectedItem());
        int index = current < 0 ? (direction < 0 ? hits.size() - 1 : 0)
                : Math.floorMod(current + direction, hits.size());
        matches.setText((index + 1) + " / " + hits.size());
        locate(hits.get(index));
    }

    @FXML private void openInfo() {
        if (activeConversation != null && !details.isVisible()) toggleInfo();
    }

    @FXML private void toggleInfo() {
        if (activeConversation == null || panelMotion != null) return;
        boolean open = !details.isVisible();
        collapsed = !open;
        narrowOpen = open && workspace.getWidth() < 1050;
        setPanel(open, true);
    }

    void setCallHandler(BiConsumer<User, String> handler) {
        callHandler = handler;
        updateIdentity();
    }

    private User peer() {
        return activeConversation == null || activeConversation.isGroup() ? null : peers.get(activeConversation.getId());
    }

    private String peerDescription() {
        if (activeConversation != null && activeConversation.isGroup()) return memberCount(activeConversation);
        return peer() == null ? "" : "@" + peer().getUsername() + (peer().isOnline() ? " · Online" : "");
    }

    @FXML private void audioCall() { call("AUDIO"); }
    @FXML private void videoCall() { call("VIDEO"); }
    private void call(String type) {
        if (activeConversation.isGroup()) groupCall.accept(activeConversation, type);
        else callHandler.accept(peer(), type);
    }

    private void updateIdentity() {
        boolean active = activeConversation != null;
        show(audio, peer() != null && callHandler != null || active && activeConversation.isGroup()
                && activeConversation.getParticipants().size()>1 && groupCall != null);
        show(video, audio.isVisible());
        show(info, active);
        show(find, active);
        show(peerAvatar, active);
        if (!active) {
            show(conversationSubtitle, true);
            show(details, false);
            show(findBar, false);
            sections.getChildren().clear();
            identity.getChildren().clear();
            peerAvatar.getChildren().clear();
            layoutPanels();
        } else {
            String title = activeConversation.getTitle();
            peerAvatar.getChildren().setAll(avatar(activeConversation, "avatar-md"));
            if (!recording) restoreSubtitle();
            if (details.isVisible()) {
                buildDetails(activeConversation);
            }
        }
        if (!active) messageList.setPlaceholder(new Label("Choose a chat to see your messages"));
    }

    private StackPane avatar(Conversation chat, String size) {
        User user = peers.get(chat.getId());
        return Avatars.workspace(chat.getTitle(), chat.isGroup() ? chat.getAvatar() :
                user == null ? null : user.getProfilePicture(), size);
    }

    private static String memberCount(Conversation chat) {
        int size = chat.getParticipants().size();
        return size + (size == 1 ? " member" : " members");
    }

    private static String preview(Conversation chat, Message last) {
        String sender = chat.isGroup() && last.getSenderName() != null ? last.getSenderName() + " · " : "";
        return sender + summary(last);
    }

    private Button shortcut(String text, String icon, Runnable action) {
        Button button = new Button("", new FontIcon(icon));
        button.getStyleClass().add("icon-button");
        button.setTooltip(new Tooltip(text));
        button.setAccessibleText(text);
        button.setOnAction(e -> action.run());
        return button;
    }

    private static final java.util.regex.Pattern LINK = java.util.regex.Pattern.compile("(?i)https?://[^\\s<>]+");

    private void buildDetails(Conversation chat) {
        detailsTitle.setText(chat.isGroup() ? "Group info" : "Contact info");
        Label name = new Label(chat.getTitle());
        name.getStyleClass().add("section-title");
        name.setWrapText(true);
        name.setMinWidth(0);
        HBox quick = new HBox(10);
        quick.setAlignment(Pos.CENTER);
        if (audio.isVisible()) quick.getChildren().addAll(
                shortcut("Audio call", "mdi2p-phone-outline", audio::fire),
                shortcut("Video call", "mdi2v-video-outline", video::fire));
        quick.getChildren().add(shortcut("Find in chat", "mdi2m-magnify", () -> {
            if (!findBar.isVisible()) toggleFind();
            query.requestFocus();
        }));
        identity.getChildren().setAll(avatar(chat, "avatar-lg"), name);
        if (!peerDescription().isBlank()) identity.getChildren().add(new Label(peerDescription()));
        identity.getChildren().add(quick);
        sections.getChildren().clear();
        Label about = new Label(chat.isGroup() ? chat.getDescription() : null);
        if (about.getText() == null || about.getText().isBlank())
            about.setText(chat.isGroup() ? "No group description" : "No bio shared");
        about.setWrapText(true);
        about.setMinWidth(0);
        about.getStyleClass().add("info-note");
        section(chat.isGroup() ? "Description" : "About", about);
        if (chat.isGroup()) {
            VBox roster = new VBox(7);
            for (User member : chat.getParticipants()) {
                Label label = new Label(member.getFullName());
                label.setMinWidth(0);
                label.setMaxWidth(Double.MAX_VALUE);
                HBox.setHgrow(label, Priority.ALWAYS);
                HBox row = new HBox(8, Avatars.workspace(member.getFullName(), member.getProfilePicture(), "avatar-sm"), label);
                row.setAlignment(Pos.CENTER_LEFT);
                if (java.util.Objects.equals(member.getId(), chat.getAdminId())) row.getChildren().add(new Label("Admin"));
                roster.getChildren().add(row);
            }
            if (groupManager != null && chat.getAdminId() != null && session.getCurrentUser() != null && client.signedInAs(session.getCurrentUser().getId())) {
                Button manage = new Button("Manage group");
                manage.getStyleClass().add("button-secondary");
                manage.setOnAction(e -> groupManager.accept(chat));
                roster.getChildren().add(manage);
            }
            section("Participants", roster);
        }
        var media = new javafx.scene.layout.FlowPane(6, 6);
        media.setPrefWrapLength(215);
        VBox files = new VBox(4), links = new VBox(4), voices = new VBox(4);
        for (Message msg : messageList.getItems().reversed()) {
            Attachment a = msg.getAttachment();
            if (msg.isVoice()) {
                String length = msg.getDurationMs() == null ? "" : " · " + clock(msg.getDurationMs()/1000);
                voices.getChildren().add(jump(msg, msg.getSenderName() + length, "mdi2m-microphone-outline"));
            } else if (a != null && (a.getFileType() == FileType.IMAGE || a.getFileType() == FileType.VIDEO)) {
                Button tile = shortcut(a.getFileName(), a.getFileType() == FileType.IMAGE ?
                        "mdi2i-image-outline" : "mdi2v-video-outline", () -> locate(msg));
                tile.getStyleClass().add("thumb-tile");
                media.getChildren().add(tile);
                if (a.getFileType() == FileType.IMAGE) {
                    getMediaPreviewFile(a).whenComplete((file, error) -> onFx(() -> {
                        if (error == null)
                            tile.setGraphic(new ImageView(new Image(file.toURI().toString(), 62, 56, true, true, true)));
                    }));
                }
            } else if (a != null) {
                Button file = jump(msg, a.getFileName(), "mdi2f-file-outline");
                file.setMaxWidth(Double.MAX_VALUE);
                HBox.setHgrow(file, Priority.ALWAYS);
                VBox line = new VBox(file);
                line.setMinWidth(0);
                if (a.getFileSize() != null) line.getChildren().add(new Label(formatFileSize(a.getFileSize())));
                HBox.setHgrow(line, Priority.ALWAYS);
                Button save = shortcut("Download " + a.getFileName(), "mdi2d-download-outline", () -> download(a, null));
                files.getChildren().add(new HBox(4, line, save));
            }
            if (msg.getContent() != null) {
                var matcher = LINK.matcher(msg.getContent());
                while (matcher.find()) links.getChildren().add(jump(msg, matcher.group(), "mdi2l-link-variant"));
            }
        }
        section("Photos & videos", media);
        section("Documents", files);
        section("Links", links);
        section("Voice messages", voices);
    }

    private Button jump(Message message, String text, String icon) {
        Button b = shortcut("Show in chat · " + text, icon, () -> locate(message));
        b.setText(text);
        b.getStyleClass().setAll("shared-link");
        b.setMinWidth(0);
        b.setMaxWidth(222);
        return b;
    }

    private void section(String title, Node content) {
        Label label = new Label(title);
        label.getStyleClass().add("section-title");
        sections.getChildren().addAll(new Separator(), label);
        if (content instanceof javafx.scene.layout.Pane pane && pane.getChildren().isEmpty()) {
            Label empty = new Label("Nothing shared yet");
            empty.getStyleClass().add("info-note");
            sections.getChildren().add(empty);
        } else sections.getChildren().add(content);
    }

    private String formatFileSize(long size) {

        if (size < 1024) {
            return size + " B";
        }

        if (size < 1024 * 1024) {
            return String.format("%.1f KB", size / 1024.0);
        }

        if (size < 1024L * 1024 * 1024) {
            return String.format("%.1f MB", size / (1024.0 * 1024));
        }

        return String.format("%.1f GB", size / (1024.0 * 1024 * 1024));
    }
    // =========================================================
    // VOICE PLAYERS IN THE MESSAGE LIST
    // =========================================================

    /** The same player is reused while the cell is recycled, so playback is never interrupted. */
    private VoiceMessageView voiceViewFor(Message message) {

        return voiceViews.computeIfAbsent(
                message.getId(),
                id -> new VoiceMessageView(
                        message.getAttachmentId(),
                        message.getDurationMs() == null ? 0 : message.getDurationMs(),
                        client::downloadVoice,
                        this::showError
                )
        );
    }

    private void disposeVoiceViews() {

        voiceViews.values().forEach(VoiceMessageView::dispose);
        voiceViews.clear();
    }

    // =========================================================
    // VOICE RECORDING
    // =========================================================

    @FXML
    private void toggleVoiceRecording() {

        if (activeConversation == null) {
            showFeedback(
                    "Open a conversation first.",
                    FeedbackBanner.Type.INFO
            );
            return;
        }

        if (sending) return;

        if (!recording) {
            startVoiceRecording();
        } else {
            stopVoiceRecording(true);
        }
    }

    private void startVoiceRecording() {

        if (recording) return;

        // A previous recording that was never sent is replaced.
        discardRecordedAudio();

        TargetDataLine line = null;
        File file = null;
        try {

            AudioFormat format = new AudioFormat(
                    16000,
                    16,
                    1,
                    true,
                    false
            );
            DataLine.Info info = new DataLine.Info(
                    TargetDataLine.class,
                    format
            );

            if (!AudioSystem.isLineSupported(info)) {

                showFeedback(
                        "Audio recording is not supported on this computer.",
                        FeedbackBanner.Type.ERROR
                );

                return;
            }

            line = (TargetDataLine) AudioSystem.getLine(info);
            line.open(format);

            file = File.createTempFile("whatsapp-voice-", ".wav");
            file.deleteOnExit();

            line.start();

            recordingLine = line;
            recordedAudioFile = file;
            recording = true;

            final TargetDataLine source = line;
            final File target = file;

            recordingThread = new Thread(() -> {

                try (AudioInputStream audioStream =
                             new AudioInputStream(source)) {

                    AudioSystem.write(
                            audioStream,
                            AudioFileFormat.Type.WAVE,
                            target
                    );

                } catch (Exception e) {

                    onFx(() -> showError(e));
                }

            }, "voice-recording-thread");

            recordingThread.setDaemon(true);
            recordingThread.start();

            voiceButton.getStyleClass().add("recording");
            voiceButton.setGraphic(new FontIcon("mdi2s-stop"));
            voiceButton.setAccessibleText("Stop voice recording");

            startRecordingClock();
            recordingLimit.playFromStart();

            showFeedback(
                    "Recording in progress (3 minutes maximum). Click the microphone again to stop.",
                    FeedbackBanner.Type.INFO
            );

            updateControls();

        } catch (LineUnavailableException e) {

            abortFailedStart(line, file);

            showFeedback(
                    "The microphone is not available. Close any call or application using it, then try again.",
                    FeedbackBanner.Type.ERROR
            );

        } catch (Exception e) {

            abortFailedStart(line, file);

            showError(e);
        }
    }

    private void abortFailedStart(TargetDataLine line, File file) {

        recording = false;
        recordingLine = null;
        recordedAudioFile = null;

        if (line != null) {
            line.close();
        }

        deleteQuietly(file);
    }

    /**
     * @param keep true: keep the recording and show it ready to send;
     *             false: throw it away (conversation change, disconnection...)
     */
    private void stopVoiceRecording(boolean keep) {

        if (!recording) return;

        recording = false;

        recordingLimit.stop();
        stopRecordingClock();

        TargetDataLine line = recordingLine;
        recordingLine = null;

        if (line != null) {
            line.stop();
            line.close();
        }

        voiceButton.getStyleClass().remove("recording");
        voiceButton.setGraphic(new FontIcon("mdi2m-microphone-outline"));
        voiceButton.setAccessibleText("Record voice message");

        Thread finishedRecording = recordingThread;
        recordingThread = null;

        File file = recordedAudioFile;

        if (!keep) {
            recordedAudioFile = null;
        }

        Thread finishThread = new Thread(() -> {

            try {

                if (finishedRecording != null) {
                    finishedRecording.join();
                }

            } catch (InterruptedException e) {

                Thread.currentThread().interrupt();
                return;
            }

            if (!keep) {
                deleteQuietly(file);
                return;
            }

            onFx(() -> {

                // A newer recording replaced this one while the file was being finalized.
                if (file == null || file != recordedAudioFile) {
                    deleteQuietly(file);
                    return;
                }

                if (file.exists() && file.length() > MIN_VOICE_BYTES) {

                    displaySelectedFile(file);

                    showFeedback(
                            "Voice recording completed. Listen to it, then press Send.",
                            FeedbackBanner.Type.SUCCESS
                    );

                } else {

                    recordedAudioFile = null;
                    deleteQuietly(file);

                    showFeedback(
                            "The voice recording is too short.",
                            FeedbackBanner.Type.ERROR
                    );
                }

                updateControls();
            });

        }, "voice-recording-finish-thread");

        finishThread.setDaemon(true);
        finishThread.start();
    }

    private void startRecordingClock() {

        recordingStartedAt = System.nanoTime();

        show(conversationSubtitle, true);
        conversationSubtitle.setText("Recording… 0:00");

        recordingClock = new Timeline(
                new KeyFrame(Duration.seconds(1), event -> {

                    long seconds =
                            (System.nanoTime() - recordingStartedAt) / 1_000_000_000L;

                    conversationSubtitle.setText(
                            "Recording… " + clock(seconds)
                    );
                })
        );

        recordingClock.setCycleCount(Animation.INDEFINITE);
        recordingClock.play();
    }

    private void stopRecordingClock() {

        if (recordingClock != null) {
            recordingClock.stop();
            recordingClock = null;
        }

        restoreSubtitle();
    }

    private void restoreSubtitle() {

        show(conversationSubtitle, activeConversation == null || activeConversation.isGroup() || peer() != null);
        conversationSubtitle.setText(
                activeConversation == null
                        ? "Select a conversation to start messaging"
                        : peerDescription()
        );
    }

    private static String clock(long totalSeconds) {
        return String.format("%d:%02d", totalSeconds / 60, totalSeconds % 60);
    }

    private boolean isVoiceReady() {

        return !recording
                && recordedAudioFile != null
                && selectedFile == recordedAudioFile
                && recordedAudioFile.exists();
    }

    /** Removes an unsent recording (preview included) and its temporary file. */
    private void discardRecordedAudio() {

        File file = recordedAudioFile;

        if (file == null) return;

        if (file == selectedFile) {
            removeAttachment(); // clears the preview and deletes the file
        } else {
            recordedAudioFile = null;
            deleteQuietly(file);
        }
    }

    private static void deleteQuietly(File file) {

        if (file != null && !file.delete() && file.exists()) {
            file.deleteOnExit(); // Windows may still hold the file for a moment
        }
    }

    // =========================================================
    // SCROLL MANAGEMENT
    // =========================================================

    private void installScrollListener() {

        if (messageList == null) return;

        messageList.applyCss();

        Node node = messageList.lookup(".scroll-bar:vertical");

        if (node instanceof ScrollBar bar) {

            verticalScrollBar = bar;

            verticalScrollBar.valueProperty().addListener(
                    (observable, oldValue, newValue) -> {

                        if (isNearBottom()) {
                            resetNewMessageIndicator();
                        } else if (!messageList.getItems().isEmpty()) {
                            if (pendingNewMessages == 0) scrollBottomButton.setText("Latest ↓");
                            show(scrollBottomButton, true);
                        }
                    }
            );

        } else if (scrollListenerRetries < 10) {

            scrollListenerRetries++;

            Platform.runLater(this::installScrollListener);
        }
    }

    private boolean isNearBottom() {

        if (verticalScrollBar == null) return true;

        double remaining = verticalScrollBar.getMax()
                - verticalScrollBar.getValue();

        return remaining <= Math.max(
                0.001,
                verticalScrollBar.getMax() * 0.03
        );
    }

    @FXML
    private void scrollToBottom() {

        scrollToLatest();

        Platform.runLater(() -> {

            if (verticalScrollBar != null) {
                verticalScrollBar.setValue(
                        verticalScrollBar.getMax()
                );
            }
        });
    }

    private void scrollToLatest() {

        if (!messageList.getItems().isEmpty()) {
            messageList.scrollTo(
                    messageList.getItems().size() - 1
            );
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

    @FXML public void focusContactInput() {
        showSheet(false);
    }

    // CONNECTION
    // =========================================================

    @FXML
    private void toggleDevTools() {

        setDevToolsExpanded(!devToolsPanel.isVisible());
    }

    private void setDevToolsExpanded(boolean expanded) {

        devToolsPanel.setVisible(expanded);
        devToolsPanel.setManaged(expanded);

        devToolsChevron.setIconLiteral(
                expanded
                        ? "mdi2c-chevron-down"
                        : "mdi2c-chevron-right"
        );

        devToolsToggle.setAccessibleText(
                (expanded ? "Hide" : "Show") + " developer tools"
        );

        if (expanded) {
            FeedbackBanner.hide(feedbackBanner);
        }
    }

    @FXML
    void connect() {

        if (connecting) return;

        connecting = true;

        updateConnectionStatus(
                "Connecting to chat server…",
                "connecting"
        );

        dismissFeedback();
        updateControls();

        client.connect()
                .thenCompose(ignored -> client.listUsers())
                .whenComplete((users, error) -> onFx(() -> {

                    connecting = false;

                    if (error != null) {

                        updateConnectionStatus(
                                "Chat server unavailable",
                                "disconnected"
                        );

                        showError(error);

                    } else {

                        userSelector.getItems().setAll(users);
                        userSelector.getSelectionModel().selectFirst();

                        User current = session.getCurrentUser();

                        if (current != null) {

                            setDevToolsExpanded(false);

                            updateConnectionStatus(
                                    "Connected as @" + current.getUsername(),
                                    "connected"
                            );

                            refresh();

                        } else {

                            setDevToolsExpanded(true);
                            showSettings();

                            updateConnectionStatus(
                                    "Connected · select a development user",
                                    "connected"
                            );

                            showFeedback(
                                    users.isEmpty()
                                            ? "No users in the database. Create an account first, then refresh."
                                            : "Choose an account in Developer tools to use this chat window.",
                                    FeedbackBanner.Type.INFO
                            );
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

        client.selectUser(selected.getId())
                .whenComplete((user, error) -> onFx(() -> {

                    selectingUser = false;

                    if (error != null) {

                        showError(error);

                    } else {

                        session.setCurrentUser(user);

                        setDevToolsExpanded(false);
                        hideSheet();

                        updateConnectionStatus(
                                "Connected as @" + user.getUsername(),
                                "connected"
                        );

                        showFeedback(
                                "Add an existing contact by username or phone number to start chatting.",
                                FeedbackBanner.Type.INFO
                        );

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

                showFeedback(
                        users.isEmpty()
                                ? "No existing users found in the database."
                                : "Choose an existing user in Developer tools.",
                        FeedbackBanner.Type.INFO
                );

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

            this.contacts = List.copyOf(contacts);
            filterContacts();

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

        if (addingContact || addContactButton.isDisabled()) return;
        addingContact = true;
        long generation = accountGeneration;
        clearContactError();
        updateControls();

        client.addContact(identifier)
                .whenComplete((contact, error) -> onFx(() -> {
                    if (generation != accountGeneration) return;
                    addingContact = false;

                    if (error != null) {

                        Throwable cause = rootCause(error);

                        if (cause instanceof IllegalArgumentException) {
                            showContactError(cause.getMessage());
                        } else {
                            showError(cause);
                        }

                    } else {

                        contactInput.clear();
                        contactSearch.setText(contact.getUsername());

                        showFeedback(
                                "Added " + contact.getFullName()
                                        + " to your contacts.",
                                FeedbackBanner.Type.SUCCESS
                        );

                        loadContacts();
                    }

                    updateControls();
                }));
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
    // MEDIA FILE SELECTION
    // =========================================================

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

        if (messageInput != null
                && messageInput.getScene() != null) {

            window = messageInput.getScene().getWindow();
        }

        File file = fileChooser.showOpenDialog(window);

        if (file != null) {

            // Choosing another attachment replaces an unsent voice recording.
            discardRecordedAudio();

            displaySelectedFile(file);
        }
    }

    // =========================================================
    // DISPLAY SELECTED FILE
    // =========================================================

    private void displaySelectedFile(File file) {

        selectedFile = file;

        clearPreviewPlayer();

        attachmentPreview.getChildren().clear();

        String name = file.getName().toLowerCase();

        boolean voice = file == recordedAudioFile && name.endsWith(".wav");

        if (name.matches(".*\\.(png|jpg|jpeg|gif|webp)$")) {

            showImagePreview(file);

        } else if (name.matches(".*\\.(mp4|avi|mov|mkv)$")) {

            showVideoPreview(file);

        } else if (name.endsWith(".wav")) {

            showAudioPreview(file);

        } else {

            showDocumentPreview(file);
        }

        Label badge = new Label(voice ? "Voice message" : "Ready to send");
        badge.getStyleClass().add("preview-badge");

        Label hint = new Label(
                voice
                        ? "Ready to send. Press the send button, or remove it to cancel."
                        : "Ready to send. Press the send button to attach this file."
        );

        hint.getStyleClass().add("preview-hint");
        hint.setWrapText(true);
        hint.setMaxWidth(230);

        VBox meta = new VBox(6, badge, hint);
        meta.visibleProperty().bind(attachmentPreview.widthProperty().greaterThan(520));
        meta.managedProperty().bind(meta.visibleProperty());
        meta.getStyleClass().add("attachment-preview-meta");

        HBox.setHgrow(meta, Priority.ALWAYS);

        attachmentPreview.getChildren().addAll(
                meta,
                createRemoveAttachmentButton()
        );

        attachmentPreview.setVisible(true);
        attachmentPreview.setManaged(true);

        updateControls();
    }

    private Button createRemoveAttachmentButton() {

        Button removeButton = new Button();

        removeButton.setGraphic(
                new FontIcon("mdi2c-close")
        );

        removeButton.getStyleClass().add("preview-remove-button");

        removeButton.setAccessibleText(
                "Remove attachment preview"
        );

        removeButton.setTooltip(
                new Tooltip("Remove attachment")
        );

        removeButton.setOnAction(
                event -> removeAttachment()
        );

        return removeButton;
    }

    // =========================================================
    // IMAGE PREVIEW
    // =========================================================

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

    // =========================================================
    // VIDEO PREVIEW
    // =========================================================

    private void showVideoPreview(File file) {

        try {

            Media media = new Media(
                    file.toURI().toString()
            );

            previewMediaPlayer = new MediaPlayer(media);

            MediaView mediaView =
                    new MediaView(previewMediaPlayer);

            mediaView.setFitWidth(180);
            mediaView.setFitHeight(110);
            mediaView.setPreserveRatio(true);

            Button playButton = new Button("▶");

            playButton.getStyleClass().add("video-play-button");

            playButton.setAccessibleText(
                    "Play or pause video preview"
            );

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

            StackPane preview = new StackPane(
                    mediaView,
                    playButton
            );

            preview.getStyleClass().add("media-preview-frame");

            attachmentPreview.getChildren().add(preview);

        } catch (Exception e) {

            showFeedback(
                    "Cannot preview this video format.",
                    FeedbackBanner.Type.ERROR
            );

            showDocumentPreview(file);
        }
    }

    // =========================================================
    // AUDIO PREVIEW
    // =========================================================

    private void showAudioPreview(File file) {

        // A recording waiting to be sent: a real player, to listen before sending.
        if (file == recordedAudioFile) {

            long durationMs = Math.max(0, (file.length() - 44) / 32);

            previewVoiceView = new VoiceMessageView(
                    0,
                    durationMs,
                    ignored -> CompletableFuture.completedFuture(file.toPath()),
                    this::showError
            );

            attachmentPreview.getChildren().add(previewVoiceView);
            return;
        }

        FontIcon audioIcon =
                new FontIcon("mdi2m-microphone");

        audioIcon.setIconSize(28);

        Label nameLabel = new Label(file.getName());
        nameLabel.setWrapText(true);

        Label sizeLabel = new Label(
                String.format(
                        "%.2f KB",
                        file.length() / 1024.0
                )
        );

        sizeLabel.getStyleClass().add("muted-label");

        VBox details = new VBox(
                4,
                nameLabel,
                sizeLabel
        );

        HBox audioCard = new HBox(
                10,
                audioIcon,
                details
        );

        audioCard.setAlignment(Pos.CENTER_LEFT);
        audioCard.getStyleClass().add("document-preview-card");

        attachmentPreview.getChildren().add(audioCard);
    }

    // =========================================================
    // DOCUMENT PREVIEW
    // =========================================================

    private void showDocumentPreview(File file) {

        FontIcon fileIcon =
                new FontIcon("mdi2f-file-document-outline");

        fileIcon.setIconSize(30);

        Label nameLabel = new Label(file.getName());

        nameLabel.setWrapText(true);
        nameLabel.setMaxWidth(190);

        double sizeInMB =
                file.length() / (1024.0 * 1024.0);

        Label sizeLabel = new Label(
                String.format("%.2f MB", sizeInMB)
        );

        sizeLabel.getStyleClass().add("muted-label");

        VBox details = new VBox(
                4,
                nameLabel,
                sizeLabel
        );

        HBox card = new HBox(
                10,
                fileIcon,
                details
        );

        card.setAlignment(Pos.CENTER_LEFT);
        card.getStyleClass().add("document-preview-card");

        attachmentPreview.getChildren().add(card);
    }

    // =========================================================
    // CLEAR PREVIEW PLAYERS
    // =========================================================

    private void clearPreviewPlayer() {

        if (previewMediaPlayer != null) {

            previewMediaPlayer.stop();
            previewMediaPlayer.dispose();

            previewMediaPlayer = null;
        }

        if (previewVoiceView != null) {

            previewVoiceView.dispose();

            previewVoiceView = null;
        }
    }

    // =========================================================
    // REMOVE ATTACHMENT
    // =========================================================

    /** Hides the preview only. The selected file is NOT deleted. */
    private void clearAttachmentPreview() {

        selectedFile = null;

        clearPreviewPlayer();

        attachmentPreview.getChildren().clear();

        attachmentPreview.setVisible(false);
        attachmentPreview.setManaged(false);
    }

    /** Cancels the attachment; an unsent voice recording is deleted. */
    @FXML
    private void removeAttachment() {

        File file = selectedFile;

        boolean voice = file != null && file == recordedAudioFile;

        clearAttachmentPreview();

        if (voice) {
            recordedAudioFile = null;
            deleteQuietly(file);
        }

        updateControls();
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
        if (!client.isConnected() || session.getCurrentUser() == null) return;
        long id = (workspace.getScene() != null && !shade.isVisible() && windowFocused && activeConversation != null && openedConversationId == activeConversation.getId())
                ? openedConversationId : 0;
        if (id == lastViewingSent) return;
        lastViewingSent = id;
        client.setViewing(id).whenComplete((ok, error) -> {
            if (error != null) System.err.println("UI: setViewing failed: " + error);
        });
    }

    private void handleEvent(String type, JsonElement payload) {
        if ("GROUP_CHANGED".equals(type) && session.getCurrentUser() != null) { loadConversations(0); return; }
        if (session.getCurrentUser() == null || payload == null || !payload.isJsonObject()) return;
        if (!payload.getAsJsonObject().has("conversationId")) return;
        long conversationId = payload.getAsJsonObject().get("conversationId").getAsLong();
        long me = session.getCurrentUser().getId();
        if ("MESSAGE_DELETED".equals(type)) {
            var data = payload.getAsJsonObject();
            long id = data.get("messageId").getAsLong();
            boolean everyone = data.has("everyone") && data.get("everyone").getAsBoolean();
            previews.remove(conversationId);
            for (Conversation chat : allChats) {
                if (chat.getLatest() != null && chat.getLatest().getId() == id) chat.setLatest(null);
            }
            conversationList.refresh();
            if (activeConversation != null && activeConversation.getId() == conversationId) {
                var items = messageList.getItems();
                for (int i = 0; i < items.size(); i++) {
                    Message item = items.get(i);
                    if (item.getId() != id) continue;
                    var player = voiceViews.remove(id);
                    if (player != null) player.dispose();
                    if (everyone) {
                        item.redact();
                        items.set(i, item);
                        messageList.refresh();
                    } else items.remove(i);
                    break;
                }
                loadHistory(activeConversation);
            }
            loadConversations(0);
            return;
        }
        if ("MESSAGES_READ".equals(type) && payload.getAsJsonObject().get("readerId").getAsLong() == me) {
            allChats.stream().filter(chat -> chat.getId() == conversationId).forEach(chat -> chat.setUnread(0));
            filterChats();
            conversationList.refresh();
        }
        if (activeConversation == null || activeConversation.getId() != conversationId) return;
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
        }
    }

    private void deleteMessage(Message message) {
        if (activeConversation == null || session.getCurrentUser() == null) return;
        long generation = accountGeneration;
        boolean own = message.getSenderId() == session.getCurrentUser().getId();
        ButtonType mine = new ButtonType("Delete for me");
        ButtonType everyone = new ButtonType("Delete for everyone");
        Alert dialog = new Alert(Alert.AlertType.CONFIRMATION);
        dialog.setTitle("Delete message");
        dialog.setHeaderText("Delete this message?");
        dialog.setContentText("Previously downloaded copies will remain on other devices.");
        dialog.getButtonTypes().setAll(ButtonType.CANCEL, mine);
        if (own && !message.isDeleted()) dialog.getButtonTypes().add(everyone);
        dialog.initOwner(workspace.getScene().getWindow());
        dialog.getDialogPane().getStylesheets().add(getClass().getResource("/com/whatsapp/view/styles/app.css").toExternalForm());
        if (dark.isSelected()) dialog.getDialogPane().getStyleClass().add("dark");
        ButtonType choice = dialog.showAndWait().orElse(ButtonType.CANCEL);
        if (choice == ButtonType.CANCEL || generation != accountGeneration) return;
        client.deleteMessage(message.getConversationId(), message.getId(), choice == everyone)
                .whenComplete((ok, error) -> onFx(() -> {
                    if (generation != accountGeneration) return;
                    if (error != null) showError(error);
                    else showFeedback(choice == everyone ? "Deleted for everyone." : "Deleted for you.", FeedbackBanner.Type.SUCCESS);
                }));
    }

    private void markReadIfOpened(long conversationId) {
        if (workspace.getScene() != null && !shade.isVisible() && openedConversationId == conversationId && windowFocused) markReadLogged(conversationId);
    }

    private void markReadLogged(long conversationId) {
        client.markRead(conversationId);
    }

    // =========================================================
    // CONVERSATIONS
    // =========================================================

    @FXML
    private void openChat() {

        User contact = contactSelector.getSelectionModel().getSelectedItem();

        if (contact == null) return;

        if (openingChat || openChatButton.isDisabled()) return;
        openingChat = true;
        updateControls();
        long generation = accountGeneration;
        client.openDirectConversation(contact.getId()).whenComplete((conversation, error) -> onFx(() -> {
            if (generation != accountGeneration) return;
            openingChat = false;
            updateControls();
            if (error != null) {
                showError(error);
                return;
            }
            peers.put(conversation.getId(), contact);
            hideSheet();
            updateIdentity();
            openedConversationId = conversation.getId();
            markReadLogged(conversation.getId());
            loadConversations(conversation.getId());
        }));
    }

    private void loadConversations(long requestedId) {

        long generation = accountGeneration;
        if (allChats.isEmpty()) conversationList.setPlaceholder(new Label("Loading chats…"));
        if (requestedId > 0) pendingOpen = requestedId;
        long request = ++listRequest;
        client.listConversations().whenComplete((conversations, error) -> onFx(() -> {
            if (generation != accountGeneration || request != listRequest) return;
            if (error != null) {
                Button retryList = new Button("Retry loading chats");
                retryList.getStyleClass().add("button-secondary");
                retryList.setOnAction(e -> loadConversations(requestedId));
                conversationList.setPlaceholder(retryList);
                showError(error);
                return;
            }

            allChats = List.copyOf(conversations);
            for (Conversation chat : allChats) {
                if (!chat.isGroup() && session.getCurrentUser() != null) chat.getParticipants().stream()
                        .filter(user -> user.getId() != session.getCurrentUser().getId()).findFirst()
                        .ifPresent(user -> peers.put(chat.getId(), user));
            }
            long openId = pendingOpen;
            pendingOpen = 0;
            if (openId > 0) { search.clear(); useFilter("All"); }
            filterChats();
            long id = openId > 0 ? openId : activeConversation == null ? 0 : activeConversation.getId();
            Conversation target = conversations.stream().filter(chat -> chat.getId() == id)
                    .findFirst().orElse(conversations.isEmpty() ? null : conversations.getFirst());
            if (target != null && conversationList.getItems().contains(target)) {
                conversationList.getSelectionModel().select(target);
            }
            selectConversation(target);
            if (openId > 0 && target != null && target.getId() == openId) openActiveConversation();
        }));
    }

    private void selectConversation(Conversation conversation) {

        if (updatingConversations) return;

        if (conversation == null) {

            stopVoiceRecording(false);
            disposeVoiceViews();

            activeConversation = null;
            messageList.getItems().clear();
            updateIdentity();
            openedConversationId = 0;

            conversationTitle.setText("Messages");

            conversationSubtitle.setText(
                    "Select a conversation to start messaging"
            );

            removeAttachment();
            updateControls();
            syncViewing();

            return;
        }

        if (activeConversation != null
                && activeConversation.getId() == conversation.getId()) {
            activeConversation = conversation;
            conversationTitle.setText(conversation.getTitle());
            updateIdentity();
            return;
        }

        // A recording belongs to the conversation where it was made.
        stopVoiceRecording(false);

        // Stops playback and releases the audio of the previous conversation.
        disposeVoiceViews();

        activeConversation = conversation;
        messageList.getItems().clear();
        layoutPanels();
        query.clear();
        show(findBar, false);
        updateIdentity();

        conversationTitle.setText(conversation.getTitle());

        conversationSubtitle.setText(
                peerDescription()
        );

        messageInput.clear();

        removeAttachment();
        resetNewMessageIndicator();

        updateControls();

        loadHistory(conversation);
        syncViewing();
    }

    private void loadHistory(Conversation conversation) {

        long request = ++historyRequest;

        if (messageList.getItems().isEmpty()) messageList.setPlaceholder(new Label("Loading messages…"));
        client.listMessages(conversation.getId()).whenComplete((messages, error) -> onFx(() -> {

            if (request != historyRequest
                    || activeConversation == null
                    || activeConversation.getId()
                    != conversation.getId()) {

                return;
            }

            if (error != null) {
                Button reload = new Button("Retry loading messages");
                reload.getStyleClass().add("button-secondary");
                reload.setOnAction(e -> loadHistory(conversation));
                messageList.setPlaceholder(reload);
                showError(error);
                return;
            }
            messageList.setPlaceholder(new Label("Send the first message"));
            TreeMap<Long, Message> merged =
                    new TreeMap<>();

            messageList.getItems().forEach(
                    message -> merged.put(
                            message.getId(),
                            message
                    )
            );

            messages.forEach(
                    message -> merged.put(
                            message.getId(),
                            message
                    )
            );

            boolean follow = messageList.getItems().isEmpty() || isNearBottom();
            messageList.getItems().setAll(merged.values());
            if (follow) scrollToLatest();

            markReadIfOpened(conversation.getId());
        }));
    }
    // =========================================================
    // SEND MESSAGE
    // =========================================================
    private FileType getAttachmentType(File file) {

        String name = file.getName().toLowerCase();

        if (name.matches(".*\\.(png|jpg|jpeg|gif|webp|bmp)$")) {
            return FileType.IMAGE;
        }

        if (name.matches(".*\\.(mp4|mov|avi|mkv|webm)$")) {
            return FileType.VIDEO;
        }

        return FileType.FILE;
    }

    @FXML
    private void sendMessage() {

        if (activeConversation == null || sending || recording) return;

        // Keep voice sending unchanged.
        if (isVoiceReady()) {
            sendVoiceMessage();
            return;
        }

        File file = selectedFile;
        String content = messageInput.getText();

        if (file == null && content.isBlank()) return;

        if (content.length() > 10000) {
            showFeedback(
                    "Messages can contain at most 10,000 characters.",
                    FeedbackBanner.Type.ERROR
            );
            return;
        }

        long conversationId = activeConversation.getId();

        sending = true;
        updateControls();

        if (file != null) {

            FileType fileType = getAttachmentType(file);

            client.sendAttachment(conversationId, file, fileType)
                    .whenComplete((message, error) -> onFx(() -> {

                        sending = false;

                        if (error != null) {
                            showError(error);
                        } else {

                            receiveMessage(message);

                            if (selectedFile == file) {
                                clearAttachmentPreview();
                            }

                            showFeedback(
                                    "Attachment sent successfully.",
                                    FeedbackBanner.Type.SUCCESS
                            );
                        }

                        updateControls();
                    }));

            return;
        }

        client.sendMessage(conversationId, content)
                .whenComplete((message, error) -> onFx(() -> {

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


                    }

                    updateControls();
                }));
    }

    private void sendVoiceMessage() {

        File file = recordedAudioFile;
        long conversationId = activeConversation.getId();

        // The upload now owns the file: detach it from the composer so that
        // changing conversation cannot delete it while it is being read.
        recordedAudioFile = null;
        clearAttachmentPreview();

        sending = true;
        updateControls();

        showFeedback("Sending voice message…", FeedbackBanner.Type.INFO);

        client.sendVoiceMessage(conversationId, file.toPath())
                .whenComplete((message, error) -> onFx(() -> {

                    sending = false;

                    if (error != null) {

                        showError(error);

                        // Let the user retry if nothing else happened in the meantime.
                        if (file.exists()
                                && activeConversation != null
                                && activeConversation.getId() == conversationId
                                && selectedFile == null
                                && recordedAudioFile == null
                                && !recording) {

                            recordedAudioFile = file;
                            displaySelectedFile(file);

                        } else {

                            deleteQuietly(file);
                        }

                    } else {

                        deleteQuietly(file);

                        receiveMessage(message);

                        showFeedback(
                                messageInput.getText().isBlank()
                                        ? "Voice message sent."
                                        : "Voice message sent. Your text is still in the box.",
                                FeedbackBanner.Type.SUCCESS
                        );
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
                && activeConversation.getId()
                == message.getConversationId()) {

            if (message.getSenderId()
                    != session.getCurrentUser().getId()) {

                markReadIfOpened(message.getConversationId());
            }

            if (messageList.getItems().stream()
                    .noneMatch(
                            existing -> existing.getId()
                                    == message.getId()
                    )) {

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

        previews.put(message.getConversationId(), summary(message));
        loadConversations(0);
    }
    // =========================================================
    // DISCONNECTION
    // =========================================================

    private void disconnected(String reason) {

        stopVoiceRecording(false);
        disposeVoiceViews();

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

        resetWorkspace();
        conversationList.getItems().clear();
        messageList.getItems().clear();

        conversationTitle.setText("Messages");

        conversationSubtitle.setText(
                "Select a conversation to start messaging"
        );

        removeAttachment();
        clearContactError();
        resetNewMessageIndicator();

        updateConnectionStatus(
                "Disconnected",
                "disconnected"
        );

        showFeedback(
                reason + " Use Connect to try again.",
                FeedbackBanner.Type.ERROR
        );

        updateControls();
    }

    // =========================================================
    // CONNECTION STATUS
    // =========================================================

    private void updateConnectionStatus(
            String text,
            String stateClass) {

        connectionLabel.setText(stateClass.equals("connected") && session.getCurrentUser() != null ? "Online" : text);
        connectionLabel.setTooltip(new Tooltip(text));

        statusDot.getStyleClass().setAll(
                "status-dot",
                stateClass
        );
    }

    private void showFeedback(
            String message,
            FeedbackBanner.Type type) {

        feedbackTimer.stop();

        FeedbackBanner.show(
                feedbackBanner,
                feedbackIcon,
                feedbackLabel,
                type,
                message
        );

        if (type != FeedbackBanner.Type.ERROR) {
            feedbackTimer.playFromStart();
        }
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

        show(retry, !connected && !connecting);
        boolean selected = connected
                && session.getCurrentUser() != null;

        connectButton.setDisable(
                connecting || connected
        );

        refreshButton.setDisable(
                !connected || selectingUser
        );

        userSelector.setDisable(
                !connected || selected || selectingUser
        );

        useUserButton.setDisable(
                !connected
                        || selected
                        || selectingUser
                        || userSelector.getValue() == null
        );

        addContactButton.setText(addingContact ? "Adding…" : "Add");
        openChatButton.setText(openingChat ? "Opening…" : "Open chat");
        contactSelector.setDisable(!selected || openingChat);
        contactInput.setDisable(!selected);

        addContactButton.setDisable(
                !selected || addingContact || contactInput.getText().isBlank()
        );

        openChatButton.setDisable(
                !selected || openingChat || contactSelector.getSelectionModel().getSelectedItem() == null
        );

        attachMenuButton.setDisable(
                !selected || activeConversation == null || recording || sending
        );

        messageInput.setDisable(
                !selected || activeConversation == null || sending || recording
        );

        // SCRUM-20: the send button is also enabled when a voice message is ready.
        sendButton.setDisable(
                !selected
                        || activeConversation == null
                        || sending || recording
                        || (messageInput.getText().isBlank()
                        && selectedFile == null
                        && !isVoiceReady())
        );

        boolean ready = !messageInput.getText().isBlank() || selectedFile != null || isVoiceReady();
        show(sendButton, !recording && (ready || sending));
        sendButton.setAccessibleText(sending ? "Sending…" : "Send message");
        show(voiceButton, recording || !sendButton.isVisible());
        voiceButton.setDisable(
                !selected
                        || activeConversation == null
                        || sending
        );
    }

    // =========================================================
    // ASYNC OPERATIONS
    // =========================================================

    private <T> void complete(
            CompletableFuture<T> future,
            Consumer<T> action) {

        long generation = accountGeneration;
        future.whenComplete((value, error) -> onFx(() -> {
            if (generation != accountGeneration) return;

            if (error != null) {

                showError(error);

            } else {

                action.accept(value);
            }
        }));
    }

    private void showError(Throwable error) {

        Throwable cause = rootCause(error);

        showFeedback(
                cause.getMessage() == null
                        ? "The request could not be completed."
                        : cause.getMessage(),
                FeedbackBanner.Type.ERROR
        );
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

        session.currentUserProperty().removeListener(accountListener);
        closed = true;

        feedbackTimer.stop();
        recordingLimit.stop();

        if (recordingClock != null) {
            recordingClock.stop();
            recordingClock = null;
        }

        if (recordingLine != null) {
            recordingLine.stop();
            recordingLine.close();
            recordingLine = null;
        }

        recording = false;

        deleteQuietly(recordedAudioFile);
        recordedAudioFile = null;

        clearPreviewPlayer();
        disposeVoiceViews();

        client.removeMessageListener(messageListener);
        client.removeDisconnectListener(disconnectListener);
        client.removeEventListener(eventListener);
    }
    private CompletableFuture<File> getMediaPreviewFile(Attachment attachment) {
        String storedName = attachment.getStoredName();

        if (storedName == null || storedName.isBlank()) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Invalid attachment name.")
            );
        }

        CompletableFuture<File> cached = mediaPreviewCache.get(storedName);
        if (cached != null && !cached.isCompletedExceptionally()
                && (!cached.isDone() || cached.getNow(null).isFile())) return cached;
        File destination = new File(System.getProperty("java.io.tmpdir"), "whatsapp_media_" + storedName);
        var pending = client.downloadAttachment(storedName, destination).thenApply(result -> destination);
        mediaPreviewCache.put(storedName, pending);
        return pending;
    }
}
