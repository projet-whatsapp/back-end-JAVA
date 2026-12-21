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
import javafx.scene.text.Font;
import javafx.scene.text.Text;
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

    private static final double BUBBLE_WIDTH_RATIO = 0.72;
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("dd MMM HH:mm");

    /** Recording stops by itself after 3 minutes (the server refuses anything longer). */
    private static final int MAX_VOICE_SECONDS = 180;

    /** 44-byte WAV header + about 0.25 s of 16 kHz / 16-bit / mono audio. */
    private static final long MIN_VOICE_BYTES = 44 + 8_000;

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
    @FXML private Button voiceButton;

    @FXML private MenuButton attachMenuButton;
    @FXML private HBox attachmentPreview;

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
    private final Map<String, File> mediaPreviewCache = new HashMap<>();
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
        contactSelector.setButtonCell(userCell());

        conversationList.setCellFactory(list -> new ListCell<>() {

            @Override
            protected void updateItem(Conversation item, boolean empty) {
                super.updateItem(item, empty);

                setText(null);
                setGraphic(null);

                if (empty || item == null) return;

                StackPane avatar =
                        Avatars.create(item.getTitle(), "avatar-md");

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
                // ---------- SCRUM-20: voice message bubble ----------
                if (message.isVoice()) {

                    VBox voiceBubble = new VBox(4, meta, voiceViewFor(message));

                    voiceBubble.getStyleClass().addAll(
                            "message-bubble",
                            own ? "own-message" : "received-message"
                    );

                    HBox voiceRow = new HBox(voiceBubble);

                    voiceRow.getStyleClass().addAll(
                            "message-row",
                            own ? "own-row" : "received-row"
                    );

                    setGraphic(voiceRow);
                    return;
                }

                // ---------- text / attachment message bubble ----------
                VBox bubble = new VBox(4, meta);

                Attachment attachment = message.getAttachment();

                if (attachment != null) {

                    bubble.getChildren().add(createAttachmentView(attachment));

                } else {

                    TextArea content = new TextArea(message.getContent());

                    content.setEditable(false);
                    content.setFocusTraversable(false);
                    content.setWrapText(true);
                    content.setPrefRowCount(1);
                    content.getStyleClass().add("message-text-area");

                    bubble.getChildren().add(content);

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

                        if (getGraphic() != null
                                && messageList.getWidth() > 0) {

                            layoutMessageContent(
                                    content,
                                    message.getContent(),
                                    messageList.getWidth()
                                            * BUBBLE_WIDTH_RATIO - 28
                            );
                        }
                    });
                }

                bubble.getStyleClass().addAll(
                        "message-bubble",
                        own ? "own-message" : "received-message"
                );

                HBox row = new HBox(bubble);

                row.getStyleClass().addAll(
                        "message-row",
                        own ? "own-row" : "received-row"
                );

                setGraphic(row);
            }

            private Node createAttachmentView(Attachment attachment) {

                VBox card = new VBox(6);
                card.setPadding(new Insets(10));
                card.setStyle(
                        "-fx-background-color: rgba(128,128,128,0.12);"
                                + "-fx-background-radius: 8;"
                );

                Label name = new Label(attachment.getFileName());
                name.setWrapText(true);
                Button downloadButton = new Button("Download");

                if (attachment.getFileType() == FileType.IMAGE) {

                    ImageView imageView = new ImageView();
                    imageView.setFitWidth(200);
                    imageView.setFitHeight(140);
                    imageView.setPreserveRatio(true);

                    Label loading = new Label("Loading image...");

                    card.getChildren().add(loading);

                    getMediaPreviewFile(attachment).whenComplete((file, error) ->
                            onFx(() -> {

                                card.getChildren().remove(loading);

                                if (error != null) {
                                    card.getChildren().add(
                                            new Label("Image preview unavailable.")
                                    );
                                    return;
                                }

                                Image image = new Image(file.toURI().toString());

                                imageView.setImage(image);

                                imageView.setOnMouseClicked(event -> {
                                    Stage stage = new Stage();

                                    ImageView largeImage = new ImageView(image);
                                    largeImage.setPreserveRatio(true);

                                    largeImage.setFitWidth(600);
                                    largeImage.setFitHeight(450);

                                    StackPane root = new StackPane(largeImage);
                                    root.setPadding(new Insets(15));

                                    stage.setTitle(attachment.getFileName());
                                    stage.setScene(new Scene(root, 650, 500));
                                    stage.setResizable(false);
                                    stage.show();
                                });

                                imageView.setStyle("-fx-cursor: hand;");
                                card.getChildren().add(imageView);
                                card.getChildren().add(downloadButton);
                            })
                    );
                } else if (attachment.getFileType() == FileType.VIDEO) {

                    Label loading = new Label("Loading video...");
                    card.getChildren().add(loading);

                    getMediaPreviewFile(attachment).whenComplete((file, error) ->
                            onFx(() -> {

                                card.getChildren().remove(loading);

                                if (error != null) {
                                    card.getChildren().add(
                                            new Label("Video preview unavailable.")
                                    );
                                    return;
                                }

                                StackPane videoPreview = new StackPane();

                                Label playIcon = new Label("▶");
                                playIcon.setStyle(
                                        "-fx-font-size: 32px;"
                                                + "-fx-text-fill: white;"
                                );

                                Label videoText = new Label("VIDEO");
                                videoText.setStyle(
                                        "-fx-text-fill: white;"
                                                + "-fx-font-size: 12px;"
                                );

                                VBox previewContent = new VBox(5, playIcon, videoText);
                                previewContent.setAlignment(Pos.CENTER);

                                videoPreview.getChildren().add(previewContent);
                                videoPreview.setPrefSize(240, 140);
                                videoPreview.setMaxSize(240, 140);
                                videoPreview.setStyle(
                                        "-fx-background-color: #303030;"
                                                + "-fx-background-radius: 10;"
                                                + "-fx-cursor: hand;"
                                );

                                videoPreview.setOnMouseClicked(event -> {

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

                                card.getChildren().addAll(
                                        videoPreview,
                                        downloadButton
                                );
                            })
                    );
                }

                String type = attachment.getFileType() == null
                        ? "FILE"
                        : attachment.getFileType().name();

                Label details = new Label(
                        type + " • " + formatFileSize(
                                attachment.getFileSize() == null
                                        ? 0
                                        : attachment.getFileSize()
                        )
                );


                downloadButton.setOnAction(event -> {

                    FileChooser chooser = new FileChooser();
                    chooser.setTitle("Save attachment");
                    chooser.setInitialFileName(attachment.getFileName());

                    File destination = chooser.showSaveDialog(
                            messageList.getScene().getWindow()
                    );

                    if (destination == null) return;

                    downloadButton.setDisable(true);

                    client.downloadAttachment(
                            attachment.getStoredName(),
                            destination
                    ).whenComplete((result, error) -> onFx(() -> {

                        downloadButton.setDisable(false);

                        if (error != null) {
                            showError(error);
                        } else {
                            showFeedback(
                                    "Attachment downloaded successfully.",
                                    FeedbackBanner.Type.SUCCESS
                            );
                        }
                    }));
                });

                if (attachment.getFileType() == FileType.FILE) {
                    card.getChildren().addAll(name, details, downloadButton);
                }
                return card;
            }
        });

        conversationList.setPlaceholder(
                new Label(
                        "No conversations yet. Open a chat with a contact."
                )
        );

        messageList.setPlaceholder(
                new Label(
                        "Choose a conversation to see its messages."
                )
        );

        conversationList.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> Platform.runLater(this::openActiveConversation));
        messageList.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> openActiveConversation());
        messageInput.focusedProperty().addListener((o, was, focused) -> { if (focused) openActiveConversation(); });
        conversationList.getSelectionModel()
                .selectedItemProperty()
                .addListener(
                        (o, old, value) -> selectConversation(value)
                );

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
        messageList.sceneProperty().addListener((o, oldScene, scene) -> { if (scene != null) hookWindow(scene); });
        installScrollListener();

        client.addMessageListener(messageListener);
        client.addDisconnectListener(disconnectListener);
        client.addEventListener(eventListener);
        updateConnectionStatus("Disconnected", "disconnected");

        updateControls();

        connect();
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
            voiceButton.setText("Stop");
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
        voiceButton.setText("Record");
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

        conversationSubtitle.setText(
                activeConversation == null
                        ? "Select a conversation to start messaging"
                        : "Direct conversation · Ctrl+Enter to send"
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
    // MESSAGE CONTENT LAYOUT
    // =========================================================

    private void layoutMessageContent(
            TextArea area,
            String text,
            double maxTextWidth) {

        double safeMax = Math.max(120, maxTextWidth);

        Text measure = new Text(
                text == null || text.isEmpty() ? " " : text
        );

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

        if (messageList == null) return;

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

        if (verticalScrollBar == null) return true;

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
    private void connect() {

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

        client.addContact(identifier)
                .whenComplete((contact, error) -> onFx(() -> {

                    if (error != null) {

                        Throwable cause = rootCause(error);

                        if (cause instanceof IllegalArgumentException) {
                            showContactError(cause.getMessage());
                        } else {
                            showError(cause);
                        }

                    } else {

                        contactInput.clear();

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

        client.deleteMessage(message.getId()).whenComplete((ok, error) -> onFx(() -> {
            if (error != null) {
                showError(error);
            } else {
                messageList.getItems().removeIf(m -> m.getId() == message.getId());
                showFeedback("Message deleted.", FeedbackBanner.Type.SUCCESS);
            }
        }));
    }

    private void markReadIfOpened(long conversationId) {
        if (openedConversationId == conversationId && windowFocused) markReadLogged(conversationId);
    }

    private void markReadLogged(long conversationId) {
        client.markRead(conversationId);
    }

    // =========================================================
    // CONVERSATIONS
    // =========================================================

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
                                item -> conversationList
                                        .getSelectionModel()
                                        .select(item),
                                () -> conversationList
                                        .getSelectionModel()
                                        .selectFirst()
                        );

            } finally {

                updatingConversations = false;
            }

            selectConversation(
                    conversationList.getSelectionModel()
                            .getSelectedItem()
            );
        });
    }
    private void selectConversation(Conversation conversation) {

        if (updatingConversations) return;

        if (conversation == null) {

            stopVoiceRecording(false);
            disposeVoiceViews();

            activeConversation = null;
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
            return;
        }

        // A recording belongs to the conversation where it was made.
        stopVoiceRecording(false);

        // Stops playback and releases the audio of the previous conversation.
        disposeVoiceViews();

        activeConversation = conversation;

        conversationTitle.setText(conversation.getTitle());

        conversationSubtitle.setText(
                "Direct conversation · Ctrl+Enter to send"
        );

        messageList.getItems().clear();
        messageInput.clear();

        removeAttachment();
        resetNewMessageIndicator();

        updateControls();

        loadHistory(conversation);
        syncViewing();
    }

    private void loadHistory(Conversation conversation) {

        long request = ++historyRequest;

        complete(
                client.listMessages(conversation.getId()),
                messages -> {

                    if (request != historyRequest
                            || activeConversation == null
                            || activeConversation.getId()
                            != conversation.getId()) {

                        return;
                    }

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

                    messageList.getItems().setAll(
                            merged.values()
                    );

                    scrollToLatest();

                    markReadIfOpened(conversation.getId());
                }
        );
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

        if (activeConversation == null || sending) return;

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

                        showFeedback(
                                "Message saved and sent.",
                                FeedbackBanner.Type.SUCCESS
                        );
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

        connectionLabel.setText(text);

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

        contactSelector.setDisable(!selected);
        contactInput.setDisable(!selected);

        addContactButton.setDisable(
                !selected || contactInput.getText().isBlank()
        );

        openChatButton.setDisable(
                !selected || contactSelector.getValue() == null
        );

        attachMenuButton.setDisable(
                !selected || activeConversation == null
        );

        messageInput.setDisable(
                !selected || activeConversation == null || sending
        );

        // SCRUM-20: the send button is also enabled when a voice message is ready.
        sendButton.setDisable(
                !selected
                        || activeConversation == null
                        || sending
                        || (messageInput.getText().isBlank()
                        && selectedFile == null
                        && !isVoiceReady())
        );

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

        synchronized (mediaPreviewCache) {
            File cachedFile = mediaPreviewCache.get(storedName);

            if (cachedFile != null && cachedFile.exists()) {
                return CompletableFuture.completedFuture(cachedFile);
            }
        }

        File destination = new File(
                System.getProperty("java.io.tmpdir"),
                "whatsapp_media_" + storedName
        );

        return client.downloadAttachment(storedName, destination)
                .thenApply(result -> {
                    synchronized (mediaPreviewCache) {
                        mediaPreviewCache.put(storedName, destination);
                    }
                    return destination;
                });
    }
}
