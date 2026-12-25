
package com.whatsapp.controller;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.whatsapp.client.ChatClient;
import com.whatsapp.client.webrtc.WebRtcClient;
import com.whatsapp.client.webrtc.WebRtcClient.MediaDeviceException;
import com.whatsapp.client.webrtc.WebRtcClient.OutgoingSignal;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.User;
import com.whatsapp.protocol.Protocol.Envelope;
import com.whatsapp.ui.Avatars;
import com.whatsapp.ui.CallState;
import com.whatsapp.ui.ChatSession;
import com.whatsapp.ui.FeedbackBanner;
import com.whatsapp.ui.Motion;

import dev.onvoid.webrtc.client.PeerState;
import dev.onvoid.webrtc.client.javafx.VideoView;

import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.animation.ScaleTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

import org.kordamp.ikonli.javafx.FontIcon;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Écran Appels.
 *
 * Toute l'interface dérive de {@link CallState}. Un appel individuel a un seul
 * participant distant ; un appel de groupe en a plusieurs (architecture Mesh),
 * tous servis par la même session {@link WebRtcClient}. Le contrôleur conserve :
 * executor WebRTC dédié, files de signaux en attente, mise en attente des
 * événements reçus avant la réponse de START_CALL, libération de la salle
 * serveur en cas d'échec média.
 */
public final class CallsController implements AutoCloseable {

    // ---------------------------------------------------------
    // HALL
    // ---------------------------------------------------------
    @FXML private BorderPane lobbyLayer;
    @FXML private Label signedInUserLabel;
    @FXML private Region serverStatusDot;
    @FXML private Label serverStatusLabel;
    @FXML private Button refreshUsersButton;
    @FXML private HBox lobbyBanner;
    @FXML private FontIcon lobbyBannerIcon;
    @FXML private Label lobbyBannerLabel;
    @FXML private ListView<User> contactList;
    @FXML private javafx.scene.control.TextField callSearch;
    @FXML private javafx.scene.control.ComboBox<String> historyFilter;
    @FXML private ListView<Recent> history;
    @FXML private Button minimize;

    private record Recent(long id, String name, String type, boolean incoming, String time,
                          String result, String duration) {}
    private final List<Recent> recents = new java.util.ArrayList<>();
    private List<User> directory = List.of();
    private java.time.LocalDateTime started;

    void onMinimize(Runnable action) {
        minimize.setOnAction(e -> action.run());
    }

    private void remember(String result) {
        if (started == null || session.getCurrentUser() == null) return;
        // Id 0 pour un groupe : pas de bouton « rappeler » vers une seule personne.
        recents.addFirst(new Recent(groupTitle == null ? remoteUserId : 0, remoteDisplayName(),
                activeCallType, incomingCall,
                started.format(java.time.format.DateTimeFormatter.ofPattern("dd MMM HH:mm")), result,
                durationDetail()));
        started = null;
        filterCalls();
    }

    private void filterCalls() {
        String term = callSearch.getText().strip().toLowerCase(Locale.ROOT);
        contactList.getItems().setAll(directory.stream().filter(user ->
                (displayName(user) + " @" + user.getUsername()).toLowerCase(Locale.ROOT).contains(term)).toList());
        history.getItems().setAll(recents.stream().filter(call -> call.name().toLowerCase(Locale.ROOT).contains(term))
                .filter(call -> switch (historyFilter.getSelectionModel().getSelectedIndex()) {
                    case 1 -> call.incoming();
                    case 2 -> !call.incoming();
                    case 3 -> "Appel manqué".equals(call.result());
                    case 4 -> "AUDIO".equals(call.type());
                    case 5 -> "VIDEO".equals(call.type());
                    default -> true;
                }).toList());
        updateLobby();
    }

    private void setupHistory() {
        historyFilter.getItems().addAll("Tous les appels", "Entrants", "Sortants", "Manqués", "Audio", "Vidéo");
        historyFilter.getSelectionModel().selectFirst();
        historyFilter.setOnAction(e -> filterCalls());
        callSearch.textProperty().addListener(o -> filterCalls());
        history.setPlaceholder(new Label("Aucun appel à afficher"));
        history.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Recent call, boolean empty) {
                super.updateItem(call, empty);
                setGraphic(null);
                if (empty || call == null) return;
                Label name = new Label(call.name());
                name.getStyleClass().add("conversation-name");
                Label when = new Label((call.incoming() ? "Entrant" : "Sortant") + " · " + call.time());
                when.getStyleClass().add("conversation-preview");
                Label result = new Label(call.result() + (call.duration() == null ? "" : " · " + call.duration()));
                result.getStyleClass().add("Appel manqué".equals(call.result()) ? "field-error" : "conversation-preview");
                VBox data = new VBox(3, name, when, result);
                data.setMinWidth(0);
                HBox.setHgrow(data, Priority.ALWAYS);
                Button callback = new Button();
                callback.getStyleClass().add("icon-button");
                setIcon(callback, "VIDEO".equals(call.type()) ? "mdi2v-video-outline" : "mdi2p-phone-outline");
                callback.setAccessibleText("Rappeler " + call.name());
                callback.setTooltip(new Tooltip(callback.getAccessibleText()));
                callback.setDisable(!usersById.containsKey(call.id()) || !canStartCall());
                callback.setOnAction(e -> startCall(usersById.get(call.id()), call.type()));
                HBox row = new HBox(10, Avatars.create(call.name(), "avatar-md"), data, callback);
                row.prefWidthProperty().bind(history.widthProperty().subtract(24));
                row.setAlignment(Pos.CENTER_LEFT);
                setGraphic(row);
            }
        });
    }
    @FXML private VBox emptyContactsBox;
    @FXML private Label emptyContactsTitle;
    @FXML private Label emptyContactsLabel;

    // ---------------------------------------------------------
    // SCÈNE D'APPEL
    // ---------------------------------------------------------
    @FXML private javafx.scene.layout.BorderPane callWorkspace;
    @FXML private HBox meetingHeader;
    @FXML private VBox meetingChat, meetingParticipants;
    @FXML private Button toggleChat, meetingSend;
    @FXML private Label meetingTitle, meetingError;
    @FXML private javafx.scene.control.TextField meetingInput;
    @FXML private ListView<com.whatsapp.model.Message> meetingMessages;
    private long meetingId, meetingRequest;
    private boolean chatExpanded;
    @FXML private StackPane callLayer;
    @FXML private StackPane remoteVideoPane;
    @FXML private VideoView remoteVideoView;
    @FXML private javafx.scene.layout.GridPane participantGrid;

    @FXML private VBox identityBox;
    @FXML private Label callTypeLabel;
    @FXML private Region haloOuter;
    @FXML private Region haloInner;
    @FXML private StackPane avatarHolder;
    @FXML private Label peerNameLabel;
    @FXML private Label peerUsernameLabel;
    @FXML private HBox callStatusPill;
    @FXML private Region callStatusDot;
    @FXML private Label callStatusLabel;
    @FXML private Label callTimerLabel;
    @FXML private Label callDetailLabel;
    @FXML private HBox micOffBadge;
    @FXML private FontIcon micOffBadgeIcon;

    @FXML private HBox videoHeader;
    @FXML private Label headerNameLabel;
    @FXML private Region headerDot;
    @FXML private Label headerStatusLabel;

    @FXML private StackPane localPip;
    @FXML private VideoView localVideoView;
    @FXML private VBox localOffCard;
    @FXML private StackPane localOffAvatar;
    @FXML private Label localOffLabel;
    @FXML private StackPane pipMicOff;
    @FXML private FontIcon pipMicOffIcon;

    @FXML private VBox bottomDock;
    @FXML private HBox callBanner;
    @FXML private FontIcon callBannerIcon;
    @FXML private Label callBannerLabel;
    @FXML private HBox incomingControls;
    @FXML private Button rejectCallButton;
    @FXML private Button acceptCallButton;
    @FXML private HBox activeControls;
    @FXML private Button micButton;
    @FXML private Button cameraButton;
    @FXML private Button endCallButton;
    @FXML private HBox endedControls;
    @FXML private Button backToLobbyButton;

    // ---------------------------------------------------------
    // SESSION / RÉSEAU
    // ---------------------------------------------------------
    private final ChatSession session = ChatSession.getInstance();
    private final ChatClient client = session.getClient();

    private final Map<Long, User> usersById = new HashMap<>();

    /** Signaux reçus d'un participant avant la création de sa connexion. */
    private final Map<Long, Queue<String>> pendingSignals = new HashMap<>();
    /** Événements d'appel reçus avant que START_CALL n'ait retourné le callId. */
    private final List<Envelope> earlyEvents = new ArrayList<>();

    // ---------------------------------------------------------
    // PARTICIPANTS DISTANTS
    // ---------------------------------------------------------
    private static final class Remote {
        final long userId;
        final VideoView view;
        PeerState state = PeerState.NEW;
        boolean videoFlowing;
        StackPane tile;
        VBox placeholder;
        Label caption;

        Remote(long userId, VideoView view) {
            this.userId = userId;
            this.view = view;
        }
    }

    private final Map<Long, Remote> remotes = new LinkedHashMap<>();
    /** Arrivés pendant que notre ACCEPT_CALL était en cours. */
    private final Set<Long> joinedWhileAnswering = new LinkedHashSet<>();
    /** Partis pendant que notre ACCEPT_CALL était en cours. */
    private final Set<Long> departed = new LinkedHashSet<>();
    private String groupTitle;
    private int invitedCount;

    // ---------------------------------------------------------
    // ÉTAT DE L'APPEL
    // ---------------------------------------------------------
    private CallState state = CallState.IDLE;

    private String activeCallId;
    private String activeCallType;

    private long remoteUserId;
    private User remoteUser;

    private boolean incomingCall;
    private boolean outgoingCallPending;
    private boolean cancelRequested;
    private boolean answering;
    private boolean hangingUp;
    private boolean closed;

    private boolean micEnabled = true;
    private boolean cameraEnabled = true;
    private boolean remoteVideoFlowing;
    private boolean localCameraAvailable;

    private long connectedAtNanos;
    private String endTitle;
    private String endDetail;

    private String avatarShownFor;
    private String localAvatarShownFor;

    private WebRtcClient webRtcClient;
    private boolean webRtcStarting;

    // WebRTC (notamment AudioDeviceModule sous Windows) ne doit pas être
    // initialisé sur le JavaFX Application Thread, qui utilise COM en STA.
    // Un seul thread conserve aussi l'ordre start -> signal -> close.
    private final ExecutorService webRtcExecutor =
            Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "whatsapp-webrtc");
                thread.setDaemon(true);
                return thread;
            });

    // ---------------------------------------------------------
    // ANIMATIONS / MINUTEURS (thread JavaFX)
    // ---------------------------------------------------------
    private final Timeline clock =
            new Timeline(new KeyFrame(Duration.seconds(1), e -> refreshTimerText()));
    private final PauseTransition endedTimer = new PauseTransition(Duration.seconds(4));
    private final PauseTransition lobbyBannerTimer = new PauseTransition(Duration.seconds(6));
    private ParallelTransition haloOuterAnimation;
    private ParallelTransition haloInnerAnimation;

    // ---------------------------------------------------------
    // ÉCOUTEURS (déclarés après l'état : ils y font référence)
    // ---------------------------------------------------------

    // L'écran Appels est préchargé avant l'écran Messages pour recevoir les
    // invitations. Il doit donc suivre la sélection de compte effectuée ensuite
    // dans Messages et recharger la liste quand la session devient disponible.
    private final ChangeListener<User> currentUserListener =
            (observable, oldUser, newUser) -> onFx(() -> {
                updateUserLabel();

                // Déconnexion du compte : le serveur a déjà retiré l'appel, on libère le média.
                if (newUser == null && (activeCallId != null || outgoingCallPending)) {
                    resetToIdle();
                }

                if (newUser == null || oldUser != null && oldUser.getId() != newUser.getId()) {
                    directory = List.of();
                    recents.clear();
                    started = null;
                    history.getItems().clear();
                    callSearch.clear();
                }
                if (newUser == null) {
                    contactList.getItems().clear();
                    usersById.clear();
                    showLobbyBanner(FeedbackBanner.Type.INFO,
                            "Connecte-toi et sélectionne ton compte depuis Messages.");
                    updateLobby();
                    return;
                }

                if (client.isConnected()) {
                    refreshUsers();
                } else {
                    showLobbyBanner(FeedbackBanner.Type.INFO,
                            "Compte sélectionné. En attente de la connexion au serveur…");
                    updateLobby();
                }
            });

    private final Consumer<Envelope> eventListener = event -> onFx(() -> {
        try {
            handleServerEvent(event);
        } catch (RuntimeException exception) {
            System.err.printf(
                    "[CallsController] Failed to handle server event %s: %s%n",
                    event == null ? "<null>" : event.type(),
                    exception.getMessage()
            );
            exception.printStackTrace(System.err);
            showCallBanner(FeedbackBanner.Type.ERROR,
                    "Erreur lors du traitement d'un événement d'appel. Consulte la console.");
        }
    });

    /** Perte de connexion au serveur : l'appel en cours est interrompu. */
    private final Consumer<String> disconnectListener = reason -> onFx(() -> {
        if (closed) {
            return;
        }
        updateLobby();
        if (activeCallId != null || outgoingCallPending) {
            finishCall(CallState.FAILED,
                    "Connexion au serveur perdue",
                    "L'appel a été interrompu. Reconnecte-toi depuis Messages.");
        }
    });

    // ---------------------------------------------------------
    // INTÉGRATION AVEC L'APPLICATION
    // ---------------------------------------------------------
    private Runnable onCallScreenRequested = () -> { };
    private Consumer<Boolean> onCallActiveChanged = active -> { };
    private boolean lastReportedActive;

    /** Appelé quand l'écran Appels doit passer au premier plan (appel entrant). */
    public void setOnCallScreenRequested(Runnable handler) {
        this.onCallScreenRequested = Objects.requireNonNull(handler);
    }

    /** Appelé quand un appel devient actif ou cesse de l'être (pastille sidebar). */
    public void setOnCallActiveChanged(Consumer<Boolean> handler) {
        this.onCallActiveChanged = Objects.requireNonNull(handler);
        handler.accept(state.isActive());
        lastReportedActive = state.isActive();
    }

    // =========================================================
    // INITIALISATION
    // =========================================================

    @FXML
    private void initialize() {
        meetingSend.disableProperty().bind(meetingInput.textProperty().isEmpty().or(meetingInput.disabledProperty()));
        meetingMessages.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(com.whatsapp.model.Message msg, boolean empty) {
                super.updateItem(msg, empty);
                setGraphic(null);
                if (empty || msg == null || session.getCurrentUser() == null) return;
                boolean mine = session.getCurrentUser().getId() == msg.getSenderId();
                Label sender = new Label(mine ? "You" : msg.getSenderName());
                sender.getStyleClass().add("sender-title");
                Label body = new Label(MessagesController.summary(msg));
                body.setWrapText(true);
                body.setMinWidth(0);
                VBox bubble = new VBox(3, sender, body);
                bubble.getStyleClass().addAll("message-bubble", mine ? "own-message" : "received-message");
                bubble.maxWidthProperty().bind(list.widthProperty().multiply(.77));
                HBox row = new HBox(bubble);
                row.setAlignment(mine ? javafx.geometry.Pos.CENTER_RIGHT : javafx.geometry.Pos.CENTER_LEFT);
                setGraphic(row);
            }
        });

        clock.setCycleCount(Animation.INDEFINITE);
        endedTimer.setOnFinished(e -> {
            if (state.isTerminal()) {
                resetToIdle();
            }
        });
        lobbyBannerTimer.setOnFinished(e -> FeedbackBanner.hide(lobbyBanner));

        setupHistory();
        contactList.setCellFactory(list -> new ContactCell());
        contactList.setPlaceholder(new Region());

        localVideoView.setMirrored(true);
        clipPictureInPicture();

        haloOuterAnimation = pulse(haloOuter, 0);
        haloInnerAnimation = pulse(haloInner, 1000);

        setupIcons();
        Motion.pressFeedback(micButton, cameraButton, endCallButton, acceptCallButton, rejectCallButton);

        client.addEventListener(eventListener);
        client.addDisconnectListener(disconnectListener);
        session.currentUserProperty().addListener(currentUserListener);

        updateUserLabel();
        renderAll();
        refreshUsers();
    }

    private void setupIcons() {
        setIcon(refreshUsersButton, "mdi2r-refresh");
        setIcon(rejectCallButton, "mdi2p-phone-hangup");
        setIcon(acceptCallButton, "mdi2p-phone");
        setIcon(micButton, "mdi2m-microphone");
        setIcon(cameraButton, "mdi2v-video");
        setIcon(endCallButton, "mdi2p-phone-hangup");
        applyIcon(micOffBadgeIcon, "mdi2m-microphone-off");
        applyIcon(pipMicOffIcon, "mdi2m-microphone-off");

        refreshUsersButton.setTooltip(new Tooltip("Actualiser les contacts"));
        rejectCallButton.setTooltip(new Tooltip("Refuser"));
        acceptCallButton.setTooltip(new Tooltip("Accepter"));
    }

    /** Arrondit la vignette caméra locale (la vidéo ne respecte pas le border-radius CSS). */
    private void clipPictureInPicture() {
        Rectangle clip = new Rectangle();
        clip.setArcWidth(28);
        clip.setArcHeight(28);
        clip.widthProperty().bind(localPip.widthProperty());
        clip.heightProperty().bind(localPip.heightProperty());
        localPip.setClip(clip);
    }

    private ParallelTransition pulse(Region ring, double delayMillis) {
        ScaleTransition scale = new ScaleTransition(Duration.millis(2000), ring);
        scale.setFromX(1.0);
        scale.setFromY(1.0);
        scale.setToX(1.55);
        scale.setToY(1.55);
        scale.setInterpolator(Interpolator.EASE_OUT);

        FadeTransition fade = new FadeTransition(Duration.millis(2000), ring);
        fade.setFromValue(0.45);
        fade.setToValue(0.0);
        fade.setInterpolator(Interpolator.LINEAR);

        ParallelTransition pulse = new ParallelTransition(scale, fade);
        pulse.setCycleCount(Animation.INDEFINITE);
        pulse.setDelay(Duration.millis(delayMillis));
        return pulse;
    }

    // =========================================================
    // HALL : UTILISATEURS
    // =========================================================

    @FXML
    private void refreshUsers() {

        if (!client.isConnected()) {
            showLobbyBanner(FeedbackBanner.Type.ERROR,
                    "Serveur non connecté. Connecte-toi depuis Messages.");
            updateLobby();
            return;
        }

        refreshUsersButton.setDisable(true);

        client.listUsers().whenComplete((users, error) ->
                onFx(() -> {

                    if (closed) {
                        return;
                    }

                    refreshUsersButton.setDisable(!client.isConnected());

                    if (error != null) {
                        showLobbyBanner(FeedbackBanner.Type.ERROR,
                                "Impossible de charger les utilisateurs : "
                                        + rootMessage(error));
                        updateLobby();
                        return;
                    }

                    User current = session.getCurrentUser();

                    usersById.clear();
                    for (User user : users) {
                        usersById.put(user.getId(), user);
                    }

                    List<User> available = users.stream()
                            .filter(user ->
                                    current == null
                                            || user.getId() != current.getId()
                            )
                            .toList();

                    directory = available;
                    filterCalls();

                    if (current == null) {
                        showLobbyBanner(FeedbackBanner.Type.INFO,
                                "Sélectionne d'abord ton compte dans Messages.");
                    } else {
                        FeedbackBanner.hide(lobbyBanner);
                    }

                    // Un appel entrant peut avoir été reçu avant la liste des
                    // utilisateurs : on résout le nom de l'appelant maintenant.
                    if (remoteUserId > 0 && remoteUser == null) {
                        remoteUser = usersById.get(remoteUserId);
                        renderCall();
                    }

                    updateUserLabel();
                    updateLobby();
                })
        );
    }

    private void updateUserLabel() {

        User current = session.getCurrentUser();

        signedInUserLabel.setText(
                current == null
                        ? "Compte : non sélectionné"
                        : "Connecté en tant que @" + current.getUsername()
        );
    }

    private boolean canStartCall() {
        return client.isConnected()
                && session.getCurrentUser() != null
                && state == CallState.IDLE
                && activeCallId == null
                && !outgoingCallPending;
    }

    private void updateLobby() {

        boolean connected = client.isConnected();
        boolean hasUser = session.getCurrentUser() != null;

        serverStatusDot.getStyleClass().removeAll("connected", "disconnected");
        serverStatusDot.getStyleClass().add(connected ? "connected" : "disconnected");
        serverStatusLabel.setText(connected ? "Connecté" : "Déconnecté");

        refreshUsersButton.setDisable(!connected);

        boolean empty = contactList.getItems().isEmpty();
        emptyContactsBox.setVisible(empty);

        if (empty) {
            if (!connected) {
                emptyContactsTitle.setText("Serveur non connecté");
                emptyContactsLabel.setText("Connecte-toi depuis Messages pour passer des appels.");
            } else if (!hasUser) {
                emptyContactsTitle.setText("Aucun compte sélectionné");
                emptyContactsLabel.setText("Sélectionne ton compte depuis Messages.");
            } else {
                emptyContactsTitle.setText("Aucun contact disponible");
                emptyContactsLabel.setText(callSearch.getText().isBlank() ? "Aucun autre utilisateur disponible." : "Essaie un autre nom.");
            }
        }

        contactList.refresh();
        history.refresh();
    }

    private void showLobbyBanner(FeedbackBanner.Type type, String message) {
        FeedbackBanner.show(lobbyBanner, lobbyBannerIcon, lobbyBannerLabel, type, message);
        if (type == FeedbackBanner.Type.ERROR) {
            lobbyBannerTimer.stop();
        } else {
            lobbyBannerTimer.playFromStart();
        }
    }

    // =========================================================
    // DÉMARRER UN APPEL
    // =========================================================

    /** Appel individuel. */
    void startCall(User recipient, String type) {

        if (recipient == null || !readyToCall()) {
            return;
        }

        beginCall(recipient.getId(), recipient, type, false);
        outgoingCallPending = true;
        enter(CallState.OUTGOING_STARTING);

        client.startCall(recipient.getId(), type)
                .whenComplete((result, error) ->
                        onFx(() -> onCallStarted(result, error, recipient)));
    }

    /** Appel de groupe : le serveur invite tous les membres disponibles. */
    void startGroupCall(Conversation group, String type) {

        if (group == null || !group.isGroup() || !readyToCall()) {
            return;
        }

        beginCall(0, null, type, false);
        group.getParticipants().forEach(user -> usersById.put(user.getId(), user));
        outgoingCallPending = true;
        beginMeeting(group.getId());
        groupTitle = group.getTitle();
        enter(CallState.OUTGOING_STARTING);

        client.startGroupCall(group.getId(), type)
                .whenComplete((result, error) ->
                        onFx(() -> onCallStarted(result, error, null)));
    }

    private boolean readyToCall() {

        if (session.getCurrentUser() == null) {
            showLobbyBanner(FeedbackBanner.Type.ERROR,
                    "Aucun compte sélectionné. Connecte-toi depuis Messages.");
            return false;
        }

        if (!client.isConnected()) {
            showLobbyBanner(FeedbackBanner.Type.ERROR,
                    "Le client n'est pas connecté au serveur.");
            return false;
        }

        if (state.isActive() || activeCallId != null || outgoingCallPending) {
            showLobbyBanner(FeedbackBanner.Type.INFO,
                    "Un appel est déjà en cours ou en préparation.");
            return false;
        }

        // Une carte de fin encore affichée ne doit pas bloquer un nouvel appel.
        if (state.isTerminal()) {
            resetToIdle();
        }
        FeedbackBanner.hide(lobbyBanner);
        return true;
    }

    /** Réponse à START_CALL ; {@code recipient} est null pour un appel de groupe. */
    private void onCallStarted(JsonObject result, Throwable error, User recipient) {

        if (closed) {
            return;
        }

        outgoingCallPending = false;

        // Appel déjà interrompu entre-temps (perte de connexion...).
        if (state != CallState.OUTGOING_STARTING) {
            return;
        }

        if (error != null) {
            String[] message = friendlyStartError(rootMessage(error), recipient);
            finishCall(CallState.FAILED, message[0], message[1]);
            return;
        }

        String callId = jsonString(result, "callId");

        if (callId == null || callId.isBlank()) {
            finishCall(CallState.FAILED, "Appel impossible",
                    "Le serveur n'a pas retourné de callId.");
            return;
        }

        activeCallId = callId;
        incomingCall = false;
        invitedCount = (int) jsonLong(result, "invitedCount");

        // L'utilisateur a annulé avant que le callId n'arrive.
        if (cancelRequested) {
            remember("Appel annulé");
            teardownCall();
            resetToIdle();
            showLobbyBanner(FeedbackBanner.Type.INFO, "Appel annulé.");
            client.endCall(callId);
            return;
        }

        enter(CallState.OUTGOING_RINGING);

        // Une réponse (acceptation, refus...) peut précéder celle de START_CALL.
        List<Envelope> replay = List.copyOf(earlyEvents);
        earlyEvents.clear();
        replay.forEach(this::handleServerEvent);
    }

    /** Traduit les refus du serveur en messages clairs : {titre, détail}. */
    private String[] friendlyStartError(String raw, User recipient) {

        String name = recipient == null ? "Un membre" : displayName(recipient);
        String lower = raw == null ? "" : raw.toLowerCase(Locale.ROOT);

        if (lower.contains("no group member")) {
            return new String[] {"Appel impossible",
                    "Aucun membre du groupe n'est disponible (hors ligne ou déjà en appel)."};
        }
        if (lower.contains("you are already") || lower.contains("caller is already")) {
            return new String[] {"Appel impossible", "Tu es déjà en communication."};
        }
        if (lower.contains("already in a call")) {
            return new String[] {"Correspondant indisponible",
                    name + " est déjà en communication."};
        }
        if (lower.contains("offline")) {
            return new String[] {"Correspondant indisponible",
                    name + " n'est pas en ligne pour le moment."};
        }
        return new String[] {"Appel impossible",
                raw == null || raw.isBlank() ? "Erreur inconnue." : raw};
    }

    // =========================================================
    // ACCEPTER UN APPEL
    // =========================================================

    @FXML
    private void acceptIncomingCall() {

        if (activeCallId == null || !incomingCall || answering) {
            return;
        }

        String callId = activeCallId;

        answering = true;
        renderCall();

        client.acceptCall(callId)
                .whenComplete((result, error) ->
                        onFx(() -> {

                            if (closed || !Objects.equals(activeCallId, callId)) {
                                return;
                            }

                            answering = false;

                            if (error != null) {
                                finishCall(CallState.FAILED,
                                        "Impossible d'accepter l'appel",
                                        rootMessage(error));
                                return;
                            }

                            incomingCall = false;
                            enter(CallState.CONNECTING);
                            startMedia();

                            // Le dernier arrivé est le côté poli de chaque connexion.
                            if (meetingId > 0) {
                                if (result.has("participants")) {
                                    for (JsonElement id : result.getAsJsonArray("participants")) {
                                        if (!departed.contains(id.getAsLong())) {
                                            connectPeer(id.getAsLong(), true);
                                        }
                                    }
                                }
                                List.copyOf(joinedWhileAnswering)
                                        .forEach(id -> connectPeer(id, false));
                                joinedWhileAnswering.clear();
                            } else {
                                connectPeer(remoteUserId, true);
                            }
                        })
                );
    }

    // =========================================================
    // REFUSER UN APPEL
    // =========================================================

    @FXML
    private void rejectIncomingCall() {

        if (activeCallId == null || !incomingCall || answering) {
            return;
        }

        String callId = activeCallId;

        answering = true;
        renderCall();

        client.rejectCall(callId)
                .whenComplete((result, error) ->
                        onFx(() -> {

                            if (closed || !Objects.equals(activeCallId, callId)) {
                                return;
                            }

                            remember(error == null ? "Appel refusé" : "Erreur");
                            teardownCall();
                            resetToIdle();

                            if (error != null) {
                                showLobbyBanner(FeedbackBanner.Type.ERROR,
                                        "Impossible de refuser l'appel : " + rootMessage(error));
                            } else {
                                showLobbyBanner(FeedbackBanner.Type.INFO, "Appel refusé.");
                            }
                        })
                );
    }

    // =========================================================
    // TERMINER / ANNULER UN APPEL
    // =========================================================

    @FXML
    private void endCurrentCall() {

        // Annulation avant que le serveur n'ait renvoyé le callId.
        if (state == CallState.OUTGOING_STARTING && activeCallId == null) {
            cancelRequested = true;
            hangingUp = true;
            renderCall();
            return;
        }

        if (activeCallId == null || hangingUp) {
            return;
        }

        String callId = activeCallId;
        boolean wasConnected = connectedAtNanos > 0;

        hangingUp = true;
        renderCall();

        client.endCall(callId)
                .whenComplete((result, error) ->
                        onFx(() -> {

                            // Déjà traité par un événement serveur (CALL_ENDED...).
                            if (closed || !Objects.equals(activeCallId, callId)) {
                                return;
                            }

                            if (wasConnected) {
                                finishCall(CallState.ENDED,
                                        groupTitle == null ? "Appel terminé" : "Tu as quitté l'appel",
                                        durationDetail());
                            } else {
                                remember("Appel annulé");
                                teardownCall();
                                resetToIdle();
                                showLobbyBanner(
                                        error == null
                                                ? FeedbackBanner.Type.INFO
                                                : FeedbackBanner.Type.ERROR,
                                        error == null
                                                ? "Appel annulé."
                                                : "Impossible de terminer l'appel : "
                                                + rootMessage(error));
                            }
                        })
                );
    }

    @FXML
    private void backToLobby() {
        resetToIdle();
    }

    // =========================================================
    // COMMANDES MICRO / CAMÉRA
    // =========================================================

    @FXML
    private void toggleMicrophone() {

        WebRtcClient target = webRtcClient;

        if (target == null || webRtcStarting || !target.isStarted()) {
            return;
        }

        boolean enable = !micEnabled;
        micButton.setDisable(true);

        webRtcExecutor.execute(() -> {
            try {
                target.setMicrophoneEnabled(enable);
                boolean actual = target.isMicrophoneEnabled();

                onFx(() -> {
                    micButton.setDisable(false);
                    if (webRtcClient == target) {
                        micEnabled = actual;
                        renderCall();
                    }
                });
            } catch (Throwable error) {
                onFx(() -> {
                    micButton.setDisable(false);
                    showCallBanner(FeedbackBanner.Type.ERROR,
                            "Impossible de modifier le micro : " + rootMessage(error));
                });
            }
        });
    }

    @FXML
    private void toggleCamera() {

        WebRtcClient target = webRtcClient;

        if (target == null || webRtcStarting || !target.isStarted()
                || !localCameraAvailable) {
            return;
        }

        boolean enable = !cameraEnabled;
        cameraButton.setDisable(true);

        webRtcExecutor.execute(() -> {
            try {
                target.setCameraEnabled(enable);
                boolean actual = target.isCameraEnabled();

                onFx(() -> {
                    cameraButton.setDisable(false);
                    if (webRtcClient == target) {
                        cameraEnabled = actual;
                        renderCall();
                    }
                });
            } catch (Throwable error) {
                onFx(() -> {
                    cameraButton.setDisable(false);
                    showCallBanner(FeedbackBanner.Type.ERROR,
                            "Impossible de modifier la caméra : " + rootMessage(error));
                });
            }
        });
    }

    // =========================================================
    // INITIALISATION WEBRTC
    // =========================================================

    /** Relie une session média aux méthodes du contrôleur. */
    private final class MediaEvents implements WebRtcClient.Listener {
        private final String callId;
        private WebRtcClient source;

        MediaEvents(String callId) {
            this.callId = callId;
        }

        @Override
        public void onSignal(long peerId, OutgoingSignal signal) {
            sendWebRtcSignal(callId, peerId, signal);
        }

        @Override
        public void onPeerState(long peerId, PeerState peerState) {
            onFx(() -> CallsController.this.onPeerState(source, peerId, peerState));
        }

        @Override
        public void onRemoteVideo(long peerId, boolean flowing) {
            onFx(() -> {
                Remote remote = remotes.get(peerId);
                if (webRtcClient == source && remote != null) {
                    remote.videoFlowing = flowing;
                    if (meetingId == 0) {
                        remoteVideoFlowing = flowing;
                    }
                    renderCall();
                }
            });
        }

        @Override
        public void onError(String message) {
            onFx(() -> {
                if (webRtcClient == source) {
                    showCallBanner(FeedbackBanner.Type.ERROR, message);
                }
            });
        }
    }

    /** Ouvre micro et caméra une seule fois pour tout l'appel. */
    private void startMedia() {

        if (activeCallId == null || webRtcClient != null) {
            return;
        }

        final String callId = activeCallId;
        final boolean videoCall = isVideoCall();

        micEnabled = true;
        cameraEnabled = true;
        remoteVideoFlowing = false;
        localCameraAvailable = false;
        remoteVideoView.clear();
        localVideoView.clear();
        localVideoView.setVisible(false);

        MediaEvents events = new MediaEvents(callId);
        WebRtcClient created = new WebRtcClient(localVideoView, events);
        events.source = created;

        webRtcClient = created;
        webRtcStarting = true;
        renderCall();

        // Le constructeur WebRtc.builder().build() crée le module audio natif.
        // Il doit donc être exécuté hors du thread JavaFX (COM STA sous Windows).
        webRtcExecutor.execute(() -> {
            try {
                created.start(videoCall);

                onFx(() -> {
                    if (closed || webRtcClient != created) {
                        return; // teardownCall/close a déjà programmé sa fermeture.
                    }

                    webRtcStarting = false;
                    localCameraAvailable = videoCall && created.isLocalVideoAvailable();

                    if (videoCall && !localCameraAvailable) {
                        showCallBanner(FeedbackBanner.Type.INFO,
                                "Ta caméra est indisponible (peut-être utilisée par une autre "
                                        + "fenêtre ou bloquée dans les paramètres Windows). "
                                        + "Tu reçois quand même la vidéo des autres.");
                    }

                    renderCall();
                });
            } catch (Throwable error) {
                onFx(() -> {
                    if (webRtcClient == created) {
                        webRtcStarting = false;
                        String detail = error instanceof MediaDeviceException
                                ? error.getMessage()
                                + " Vérifie les autorisations du microphone "
                                + "dans les paramètres Windows."
                                : "Erreur d'initialisation WebRTC : " + rootMessage(error);
                        failCall(callId, "Impossible de démarrer l'appel", detail);
                    }
                });
            }
        });
    }

    /** Ajoute la connexion vers un participant (après startMedia, même exécuteur). */
    private void connectPeer(long userId, boolean polite) {

        WebRtcClient target = webRtcClient;

        if (target == null || userId <= 0 || remotes.containsKey(userId)) {
            return;
        }

        boolean group = meetingId > 0;
        Remote remote = new Remote(userId, group ? new VideoView() : remoteVideoView);
        remotes.put(userId, remote);
        if (group) {
            createTile(remote);
            layoutGrid();
        }

        String callId = activeCallId;
        webRtcExecutor.execute(() -> {
            try {
                target.addPeer(userId, polite, remote.view);
            } catch (Throwable error) {
                onFx(() -> {
                    if (webRtcClient != target) {
                        return;
                    }
                    if (group) {
                        remote.state = PeerState.FAILED;
                        showCallBanner(FeedbackBanner.Type.ERROR, "Connexion impossible avec "
                                + nameOf(userId) + " : " + rootMessage(error));
                        renderCall();
                    } else {
                        failCall(callId, "Impossible de démarrer l'appel", rootMessage(error));
                    }
                });
            }
        });

        Queue<String> waiting = pendingSignals.remove(userId);
        if (waiting != null) {
            waiting.forEach(signal ->
                    webRtcExecutor.execute(() -> receiveSignalSafely(target, userId, signal)));
        }
        renderCall();
    }

    /** Un participant quitte un appel de groupe : les autres continuent. */
    private void removePeer(long userId) {

        departed.add(userId);
        joinedWhileAnswering.remove(userId);
        pendingSignals.remove(userId);

        Remote remote = remotes.remove(userId);
        if (remote == null) {
            return;
        }

        WebRtcClient target = webRtcClient;
        if (target != null) {
            webRtcExecutor.execute(() -> target.removePeer(userId));
        }
        remote.view.clear();
        layoutGrid();
        showCallBanner(FeedbackBanner.Type.INFO, nameOf(userId) + " a quitté l'appel.");
        refreshGroupState();
    }

    private void onPeerState(WebRtcClient source, long peerId, PeerState peerState) {

        Remote remote = remotes.get(peerId);

        if (closed || source != webRtcClient || remote == null || peerState == null) {
            return;
        }

        remote.state = peerState;

        if (meetingId > 0) {
            // L'échec d'une seule liaison ne coupe jamais l'appel des autres.
            if (peerState == PeerState.FAILED) {
                showCallBanner(FeedbackBanner.Type.ERROR,
                        "La connexion avec " + nameOf(peerId) + " a échoué.");
            }
            refreshGroupState();
            return;
        }

        switch (peerState) {

            case CONNECTED -> {
                if (state == CallState.CONNECTING || state == CallState.RECONNECTING) {
                    markConnected();
                }
            }

            case DISCONNECTED -> {
                if (state == CallState.CONNECTED) {
                    showCallBanner(FeedbackBanner.Type.INFO,
                            "Connexion instable. Tentative de reconnexion…", "warning");
                    enter(CallState.RECONNECTING);
                }
            }

            case FAILED -> failCall(activeCallId,
                    "La connexion a échoué",
                    "Impossible d'établir ou de maintenir la liaison avec "
                            + remoteDisplayName() + ".");

            default -> {
                // NEW, CONNECTING, CLOSED : rien à confirmer à l'utilisateur.
            }
        }
    }

    private void markConnected() {
        if (connectedAtNanos == 0) {
            connectedAtNanos = System.nanoTime();
        }
        clock.play();
        hideCallBanner();
        enter(CallState.CONNECTED);
    }

    /** État global d'un appel de groupe, déduit de toutes les liaisons. */
    private void refreshGroupState() {

        if (!state.hasMedia()) {
            return;
        }

        boolean connected = remotes.values().stream().anyMatch(r -> r.state == PeerState.CONNECTED);
        boolean lost = remotes.values().stream().anyMatch(r -> r.state == PeerState.DISCONNECTED);

        if (connected && state != CallState.CONNECTED) {
            markConnected();
        } else if (!connected && lost && state == CallState.CONNECTED) {
            showCallBanner(FeedbackBanner.Type.INFO,
                    "Connexion instable. Tentative de reconnexion…", "warning");
            enter(CallState.RECONNECTING);
        } else if (remotes.isEmpty() && state == CallState.RECONNECTING) {
            enter(CallState.CONNECTED);
        } else {
            renderCall();
        }
    }

    private void receiveSignalSafely(WebRtcClient target, long senderId, String signal) {
        try {
            target.receiveSignal(senderId, signal);
        } catch (Exception error) {
            onFx(() -> {
                if (webRtcClient == target) {
                    showCallBanner(FeedbackBanner.Type.ERROR,
                            "Erreur lors du traitement du signal WebRTC : " + rootMessage(error));
                }
            });
        }
    }

    // =========================================================
    // GRILLE DES PARTICIPANTS (appels de groupe)
    // =========================================================

    private void createTile(Remote remote) {
        String name = nameOf(remote.userId);

        remote.placeholder = new VBox(Avatars.create(name, "avatar-lg"));
        remote.placeholder.setAlignment(Pos.CENTER);

        remote.view.setPrefSize(1, 1);
        remote.view.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        remote.caption = new Label(name);
        remote.caption.getStyleClass().add("call-tile-caption");
        remote.caption.setMaxWidth(Double.MAX_VALUE);
        StackPane.setAlignment(remote.caption, Pos.BOTTOM_LEFT);
        remote.caption.setMaxHeight(Region.USE_PREF_SIZE);

        remote.tile = new StackPane(remote.placeholder, remote.view, remote.caption);
        remote.tile.getStyleClass().add("call-tile");
        remote.tile.setMinSize(0, 0);
    }

    private void layoutGrid() {
        participantGrid.getChildren().clear();
        participantGrid.getColumnConstraints().clear();
        participantGrid.getRowConstraints().clear();

        int count = remotes.size();
        if (count == 0) {
            return;
        }

        int columns = (int) Math.ceil(Math.sqrt(count));
        int rows = (int) Math.ceil(count / (double) columns);

        for (int i = 0; i < columns; i++) {
            var column = new javafx.scene.layout.ColumnConstraints();
            column.setPercentWidth(100.0 / columns);
            participantGrid.getColumnConstraints().add(column);
        }
        for (int i = 0; i < rows; i++) {
            var row = new javafx.scene.layout.RowConstraints();
            row.setPercentHeight(100.0 / rows);
            participantGrid.getRowConstraints().add(row);
        }

        int index = 0;
        for (Remote remote : remotes.values()) {
            participantGrid.add(remote.tile, index % columns, index / columns);
            index++;
        }
    }

    private String participantStatus(Remote remote) {
        return switch (remote.state) {
            case CONNECTED -> "Connecté";
            case DISCONNECTED -> "Reconnexion…";
            case FAILED -> "Connexion impossible";
            default -> "Connexion…";
        };
    }

    private String nameOf(long userId) {
        User user = usersById.get(userId);
        return user == null ? "Utilisateur " + userId : displayName(user);
    }

    // =========================================================
    // ENVOI DES SIGNAUX WEBRTC
    // =========================================================

    private void sendWebRtcSignal(
            String callId,
            long targetUserId,
            OutgoingSignal signal
    ) {

        if (closed || !client.isConnected()) {
            return;
        }

        try {

            JsonElement signalData =
                    JsonParser.parseString(signal.signalData());

            client.sendRtcSignal(
                    callId,
                    targetUserId,
                    signal.signalType(),
                    signalData
            ).whenComplete((result, error) -> {

                if (error != null) {
                    onFx(() -> {
                        // Inutile de signaler un échec vers quelqu'un qui vient de partir.
                        if (remotes.containsKey(targetUserId)
                                && Objects.equals(activeCallId, callId)) {
                            showCallBanner(FeedbackBanner.Type.ERROR,
                                    "Erreur d'envoi du signal WebRTC : " + rootMessage(error));
                        }
                    });
                }
            });

        } catch (Exception e) {

            onFx(() -> showCallBanner(FeedbackBanner.Type.ERROR,
                    "Signal WebRTC invalide : " + rootMessage(e)
            ));
        }
    }

    // =========================================================
    // ÉVÉNEMENTS DU SERVEUR
    // =========================================================

    private void handleServerEvent(Envelope event) {

        if (closed || event == null || event.type() == null) {
            return;
        }

        JsonObject payload =
                event.payload() != null && event.payload().isJsonObject()
                        ? event.payload().getAsJsonObject()
                        : new JsonObject();

        if (meetingId > 0 && payload.has("conversationId") && payload.get("conversationId").getAsLong() == meetingId) {
            if ("MESSAGE_RECEIVED".equals(event.type()))
                appendMeeting(com.whatsapp.protocol.Protocol.JSON.fromJson(payload, com.whatsapp.model.Message.class));
            if ("MESSAGE_DELETED".equals(event.type()) || "GROUP_CHANGED".equals(event.type())) {
                meetingMessages.getItems().clear();
                loadMeeting();
            }
        }
        String eventCallId = jsonString(payload, "callId");

        // Notre START_CALL n'a pas encore répondu : garder l'événement pour le rejouer.
        if (activeCallId == null && outgoingCallPending && eventCallId != null
                && !"INCOMING_CALL".equals(event.type())) {
            earlyEvents.add(event);
            return;
        }

        boolean group = meetingId > 0;

        switch (event.type()) {

            case "INCOMING_CALL" -> {

                if (activeCallId != null || outgoingCallPending || eventCallId == null) {
                    return;
                }

                long callerId = jsonLong(payload, "callerId");

                if (callerId <= 0) {
                    System.err.println(
                            "[CallsController] Appel entrant invalide : identifiant de l'appelant manquant.");
                    return;
                }

                // Une carte de fin peut encore être affichée.
                beginCall(callerId, usersById.get(callerId),
                        jsonString(payload, "callType"), true);
                activeCallId = eventCallId;

                enter(CallState.INCOMING_RINGING);
                if (payload.has("groupId") && payload.get("groupId").getAsLong() > 0) {
                    beginMeeting(payload.get("groupId").getAsLong());
                }

                if (remoteUser == null && client.isConnected()) {
                    refreshUsers();
                }

                // Amène l'écran Appels au premier plan, même depuis Messages.
                onCallScreenRequested.run();
            }

            case "CALL_ACCEPTED" -> {

                if (!Objects.equals(activeCallId, eventCallId)) {
                    return;
                }

                if (group) {
                    long userId = jsonLong(payload, "userId");
                    departed.remove(userId);

                    // Pas encore dans l'appel : retenu seulement si nous sommes en train d'accepter.
                    if (state == CallState.INCOMING_RINGING) {
                        if (answering) {
                            joinedWhileAnswering.add(userId);
                        }
                        return;
                    }
                    if (state == CallState.OUTGOING_RINGING) {
                        enter(CallState.CONNECTING);
                        startMedia();
                    }
                    if (state.hasMedia()) {
                        connectPeer(userId, false);
                    }
                } else if (!incomingCall && webRtcClient == null) {
                    enter(CallState.CONNECTING);
                    startMedia();
                    connectPeer(remoteUserId, false);
                }
            }

            case "CALL_REJECTED" -> {

                if (!Objects.equals(activeCallId, eventCallId)) {
                    return;
                }

                if (!group) {
                    finishCall(CallState.ENDED, "Appel refusé",
                            remoteDisplayName() + " a refusé l'appel.");
                } else if ("ENDED".equals(jsonString(payload, "status"))) {
                    finishCall(CallState.ENDED, "Appel refusé", "Personne n'a rejoint l'appel.");
                } else if (state != CallState.INCOMING_RINGING) {
                    showCallBanner(FeedbackBanner.Type.INFO,
                            nameOf(jsonLong(payload, "userId")) + " a refusé l'appel.");
                }
            }

            case "CALL_ENDED" -> {

                if (Objects.equals(activeCallId, eventCallId)) {
                    onRemoteLeft(false);
                }
            }

            case "CALL_PARTICIPANT_LEFT" -> {

                if (Objects.equals(activeCallId, eventCallId)) {
                    if (group) {
                        removePeer(jsonLong(payload, "userId"));
                    } else {
                        onRemoteLeft(true);
                    }
                }
            }

            case "RTC_SIGNAL" -> handleRtcSignal(payload, eventCallId);

            default -> {
                // Les autres événements ne concernent pas cet écran.
            }
        }
    }

    /** L'autre participant a mis fin à l'appel, ou s'est déconnecté. */
    private void onRemoteLeft(boolean left) {

        String name = remoteDisplayName();

        if (groupTitle != null) {
            if (state == CallState.INCOMING_RINGING) {
                finishCall(CallState.ENDED, "Appel manqué", "L'appel de groupe est terminé.");
            } else {
                finishCall(CallState.ENDED, "Appel terminé", durationDetail());
            }
            return;
        }

        switch (state) {

            case INCOMING_RINGING ->
                    finishCall(CallState.ENDED, "Appel manqué",
                            name + " a raccroché avant ta réponse.");

            case OUTGOING_STARTING, OUTGOING_RINGING ->
                    finishCall(CallState.ENDED, "Correspondant indisponible",
                            name + " s'est déconnecté avant de répondre.");

            default -> {
                String base = left
                        ? name + " a quitté l'appel."
                        : name + " a mis fin à l'appel.";
                String duration = durationDetail();
                finishCall(CallState.ENDED, "Appel terminé",
                        duration == null ? base : base + " " + duration);
            }
        }
    }

    // =========================================================
    // RÉCEPTION DES SIGNAUX WEBRTC
    // =========================================================

    private void handleRtcSignal(
            JsonObject payload,
            String eventCallId
    ) {

        if (!Objects.equals(activeCallId, eventCallId)) {
            return;
        }

        long senderId = jsonLong(payload, "senderId");

        if (senderId <= 0 || meetingId == 0 && senderId != remoteUserId) {
            showCallBanner(FeedbackBanner.Type.ERROR,
                    "Signal WebRTC ignoré : expéditeur inattendu.");
            return;
        }

        JsonElement signalData = payload.get("signalData");

        if (signalData == null
                || signalData.isJsonNull()
                || !signalData.isJsonObject()) {

            showCallBanner(FeedbackBanner.Type.ERROR,
                    "Signal WebRTC reçu avec un format invalide.");
            return;
        }

        String signalJson = signalData.toString();
        WebRtcClient current = webRtcClient;

        if (current == null || !remotes.containsKey(senderId)) {
            // Le signal peut arriver avant la création de la connexion correspondante.
            pendingSignals.computeIfAbsent(senderId, id -> new ArrayDeque<>()).offer(signalJson);
            return;
        }

        // Les opérations natives restent sérialisées sur le thread dédié.
        webRtcExecutor.execute(() -> receiveSignalSafely(current, senderId, signalJson));
    }

    // =========================================================
    // CYCLE DE VIE D'UN APPEL
    // =========================================================

    /** Initialise les champs d'un nouvel appel (sortant ou entrant). */
    private void beginCall(long userId, User user, String type, boolean incoming) {
        endedTimer.stop();
        clock.stop();
        connectedAtNanos = 0;
        endTitle = null;
        endDetail = null;

        started = java.time.LocalDateTime.now();
        remoteUserId = userId;
        remoteUser = user;
        activeCallType = type;
        incomingCall = incoming;
        outgoingCallPending = false;
        cancelRequested = false;
        answering = false;
        hangingUp = false;
        groupTitle = null;
        invitedCount = 0;
        earlyEvents.clear();
        pendingSignals.clear();
        joinedWhileAnswering.clear();
        departed.clear();

        micEnabled = true;
        cameraEnabled = true;
        remoteVideoFlowing = false;
        localCameraAvailable = false;

        hideCallBanner();
    }

    /**
     * Libère les ressources de l'appel (WebRTC, signaux en attente) sans
     * toucher à l'état affiché. Les informations du correspondant sont
     * conservées pour la carte de fin.
     */
    private void teardownCall() {
        meetingId = 0;
        meetingRequest++;
        meetingMessages.getItems().clear();
        meetingInput.clear();
        meetingParticipants.getChildren().clear();
        setShown(meetingHeader, false);
        setShown(meetingChat, false);

        WebRtcClient oldClient = webRtcClient;
        webRtcClient = null;
        webRtcStarting = false;

        pendingSignals.clear();
        earlyEvents.clear();
        joinedWhileAnswering.clear();
        departed.clear();
        remotes.values().forEach(remote -> remote.view.clear());
        remotes.clear();
        layoutGrid();

        activeCallId = null;
        incomingCall = false;
        outgoingCallPending = false;
        cancelRequested = false;
        answering = false;
        hangingUp = false;

        remoteVideoFlowing = false;
        localCameraAvailable = false;

        clock.stop();

        remoteVideoView.clear();
        localVideoView.clear();

        if (oldClient != null && !webRtcExecutor.isShutdown()) {
            webRtcExecutor.execute(oldClient::close);
        }
    }

    /** Termine l'appel et affiche la carte de fin pendant quelques secondes. */
    private void finishCall(CallState terminal, String title, String detail) {
        remember(title);
        String finalDetail = detail;
        teardownCall();
        endTitle = title;
        endDetail = finalDetail;
        enter(terminal);
        endedTimer.playFromStart();
    }

    /**
     * Libère aussi la salle côté serveur lorsqu'un moteur média échoue.
     * Sans cet appel, CallManager considère encore les deux utilisateurs occupés,
     * ce qui empêche de rappeler sans redémarrer les applications.
     */
    private void failCall(String callId, String title, String detail) {
        finishCall(CallState.FAILED, title, detail);
        if (callId != null && !callId.isBlank() && client.isConnected()) {
            client.endCall(callId);
        }
    }

    /** Retourne au hall. */
    private void resetToIdle() {

        teardownCall();
        endedTimer.stop();

        remoteUserId = 0;
        remoteUser = null;
        groupTitle = null;
        activeCallType = null;
        connectedAtNanos = 0;
        endTitle = null;
        endDetail = null;
        micEnabled = true;
        cameraEnabled = true;

        hideCallBanner();
        enter(CallState.IDLE);
        updateLobby();

        if (client.isConnected() && session.getCurrentUser() != null) {
            refreshUsers();
        }
    }

    private void enter(CallState next) {
        state = next;
        renderAll();

        boolean active = next.isActive();
        if (active != lastReportedActive) {
            lastReportedActive = active;
            onCallActiveChanged.accept(active);
        }
    }

    // =========================================================
    // AFFICHAGE
    // =========================================================

    private void renderAll() {
        renderLayers();
        renderCall();
    }

    private void beginMeeting(long id) {
        meetingId = id;
        chatExpanded = true;
        groupTitle = "Appel de groupe";
        meetingTitle.setText("Group call");
        toggleChat.setText("Hide chat");
        meetingInput.setDisable(true);
        renderAll();
        loadMeeting();
    }

    private void loadMeeting() {
        long id = meetingId;
        long request = ++meetingRequest;
        setShown(meetingError, false);
        client.listConversations().whenComplete((chats, error) -> onFx(() -> {
            if (request != meetingRequest) return;
            var group = error == null ? chats.stream().filter(c -> c.getId() == id && c.isGroup()).findFirst().orElse(null) : null;
            if (group == null) {
                meetingInput.setDisable(true);
                meetingMessages.getItems().clear();
                meetingError.setText("Group chat unavailable");
                setShown(meetingError, true);
                return;
            }
            meetingTitle.setText(group.getTitle());
            groupTitle = group.getTitle();
            group.getParticipants().forEach(user -> usersById.put(user.getId(), user));
            remotes.values().forEach(remote -> remote.caption.setText(nameOf(remote.userId)));
            renderCall();
            client.listMessages(id).whenComplete((history, failure) -> onFx(() -> {
                if (request != meetingRequest) return;
                if (failure != null) { meetingError.setText(rootMessage(failure)); setShown(meetingError, true); return; }
                var merged = new java.util.TreeMap<Long, com.whatsapp.model.Message>();
                history.forEach(m -> merged.put(m.getId(), m));
                meetingMessages.getItems().forEach(m -> merged.put(m.getId(), m));
                meetingMessages.getItems().setAll(merged.values());
                if (!merged.isEmpty()) meetingMessages.scrollTo(merged.size()-1);
                meetingInput.setDisable(false);
            }));
        }));
    }

    private void appendMeeting(com.whatsapp.model.Message msg) {
        if (meetingId != msg.getConversationId() || meetingMessages.getItems().stream().anyMatch(m -> m.getId() == msg.getId())) return;
        meetingMessages.getItems().add(msg);
        meetingMessages.scrollTo(msg);
    }

    @FXML private void toggleMeetingChat() {
        chatExpanded = !chatExpanded;
        toggleChat.setText(chatExpanded ? "Hide chat" : "Show chat");
        renderLayers();
    }

    @FXML private void sendMeetingMessage() {
        if (meetingId == 0 || meetingInput.isDisabled() || meetingInput.getText().isBlank()) return;
        long id = meetingId;
        meetingInput.setDisable(true);
        client.sendMessage(id, meetingInput.getText()).whenComplete((msg, failure) -> onFx(() -> {
            if (meetingId != id) return;
            meetingInput.setDisable(false);
            setShown(meetingError, failure != null);
            if (failure != null) { meetingError.setText(rootMessage(failure)); return; }
            appendMeeting(msg);
            meetingInput.clear();
            meetingInput.requestFocus();
        }));
    }

    private void renderLayers() {

        boolean inCall = state != CallState.IDLE;
        boolean changed = callWorkspace.isVisible() != inCall;
        setShown(meetingHeader, meetingId > 0);
        setShown(meetingChat, meetingId > 0 && chatExpanded);

        lobbyLayer.setVisible(!inCall);
        lobbyLayer.setManaged(!inCall);
        setShown(callWorkspace, inCall);

        if (changed) {
            Motion.fadeIn(inCall ? callLayer : lobbyLayer);
        }
    }

    private void renderCall() {

        if (state == CallState.IDLE) {
            stopHalos();
            return;
        }

        boolean video = isVideoCall();
        boolean terminal = state.isTerminal();
        boolean mediaReady = webRtcClient != null && !webRtcStarting && state.hasMedia();
        String name = remoteDisplayName();

        // ----- Identité -----
        peerNameLabel.setText(name);
        headerNameLabel.setText(name);

        boolean group = meetingId > 0;
        String username = remoteUser == null || remoteUser.getUsername() == null
                ? ""
                : "@" + remoteUser.getUsername();
        if (groupTitle != null) {
            username = state == CallState.INCOMING_RINGING ? "Invitation de " + nameOf(remoteUserId)
                    : state == CallState.OUTGOING_RINGING && invitedCount > 0
                    ? invitedCount + " membre(s) invité(s)" : "";
        }
        peerUsernameLabel.setText(username);
        peerUsernameLabel.setVisible(!username.isEmpty());
        peerUsernameLabel.setManaged(!username.isEmpty());

        if (!Objects.equals(avatarShownFor, name)) {
            avatarShownFor = name;
            avatarHolder.getChildren().setAll(Avatars.create(name, "avatar-xl"));
        }

        callTypeLabel.setText(video ? "APPEL VIDÉO" : "APPEL AUDIO");
        callTypeLabel.setVisible(!terminal);
        callTypeLabel.setManaged(!terminal);

        // ----- Statut -----
        callStatusLabel.setText(statusText());
        styleStatusDot(callStatusDot);
        styleStatusDot(headerDot);
        callStatusPill.getStyleClass().removeAll("ended", "failed");
        if (state == CallState.ENDED) {
            callStatusPill.getStyleClass().add("ended");
        } else if (state == CallState.FAILED) {
            callStatusPill.getStyleClass().add("failed");
        }
        refreshTimerText();

        // ----- Vidéo -----
        boolean videoStage = video && state.hasMedia();
        boolean flowing = videoStage && remoteVideoFlowing;

        boolean grid = group && state.hasMedia() && !remotes.isEmpty();

        remoteVideoPane.setVisible(videoStage && !group);
        remoteVideoView.setVisible(flowing);
        setShown(participantGrid, grid);
        identityBox.setVisible(!flowing && !grid);
        videoHeader.setVisible(flowing || grid);

        for (Remote remote : remotes.values()) {
            if (remote.tile != null) {
                boolean shown = video && remote.videoFlowing;
                remote.view.setVisible(shown);
                remote.placeholder.setVisible(!shown);
                remote.caption.setText(nameOf(remote.userId) + " · " + participantStatus(remote));
            }
        }

        boolean pip = videoStage && mediaReady;
        localPip.setVisible(pip);
        localPip.setPrefSize(group ? 140 : 196, group ? 105 : 147);

        boolean cameraOff = !localCameraAvailable || !cameraEnabled;
        if (meetingId > 0 && session.getCurrentUser() != null) {
            String local = mediaReady ? (micEnabled ? "Mic on" : "Muted") + (video ? cameraOff ? " · Camera off" : " · Camera on" : "") : "Connecting";
            meetingParticipants.getChildren().setAll(
                    new Label("You · " + local, Avatars.create(session.getCurrentUser().getFullName(), "avatar-sm")));
            for (Remote remote : remotes.values()) {
                String other = nameOf(remote.userId);
                meetingParticipants.getChildren().add(new Label(other + " · " + participantStatus(remote),
                        Avatars.create(other, "avatar-sm")));
            }
        }
        localOffCard.setVisible(cameraOff);
        localOffLabel.setText(localCameraAvailable ? "Caméra coupée" : "Caméra indisponible");
        updateLocalAvatar();

        // ----- Micro coupé -----
        boolean micOff = !micEnabled && mediaReady;
        micOffBadge.setVisible(micOff && !flowing && !grid);
        micOffBadge.setManaged(micOff && !flowing && !grid);
        pipMicOff.setVisible(micOff);

        // ----- Commandes -----
        boolean ringingIn = state == CallState.INCOMING_RINGING;
        boolean live = state.isActive() && !ringingIn;

        setShown(incomingControls, ringingIn);
        setShown(activeControls, live);
        setShown(minimize, live);
        setShown(endedControls, terminal);

        acceptCallButton.setDisable(answering);
        rejectCallButton.setDisable(answering);

        setShown(micButton, mediaReady);
        setShown(cameraButton, mediaReady && video);
        micButton.setDisable(false);
        cameraButton.setDisable(!localCameraAvailable);
        endCallButton.setDisable(hangingUp);

        styleToggle(micButton, !micEnabled,
                micEnabled ? "mdi2m-microphone" : "mdi2m-microphone-off",
                micEnabled ? "Couper le micro" : "Activer le micro");
        styleToggle(cameraButton, !cameraEnabled || !localCameraAvailable,
                cameraEnabled && localCameraAvailable ? "mdi2v-video" : "mdi2v-video-off",
                !localCameraAvailable ? "Caméra indisponible"
                        : cameraEnabled ? "Couper la caméra" : "Activer la caméra");

        String endTip = !state.hasMedia() ? "Annuler l'appel"
                : group ? "Quitter l'appel" : "Raccrocher";
        endCallButton.setAccessibleText(endTip);
        endCallButton.setTooltip(new Tooltip(endTip));

        updateHalos();
    }

    private String statusText() {
        if (meetingId > 0 && state.hasMedia() && remotes.isEmpty()) {
            return "En attente d'autres participants…";
        }
        return switch (state) {
            case IDLE -> "";
            case OUTGOING_STARTING -> "Appel en cours…";
            case OUTGOING_RINGING -> "Sonnerie…";
            case INCOMING_RINGING -> isVideoCall()
                    ? "Appel vidéo entrant" : "Appel audio entrant";
            case CONNECTING -> "Connexion en cours…";
            case CONNECTED -> "Connecté";
            case RECONNECTING -> "Reconnexion…";
            case ENDED, FAILED -> endTitle == null ? "Appel terminé" : endTitle;
        };
    }

    private void styleStatusDot(Region dot) {
        dot.getStyleClass().removeAll("connected", "connecting", "disconnected");
        switch (state) {
            case CONNECTED -> dot.getStyleClass().add("connected");
            case FAILED -> dot.getStyleClass().add("disconnected");
            case IDLE, ENDED -> { }
            default -> dot.getStyleClass().add("connecting");
        }
    }

    /** Chronomètre (uniquement après CONNECTED) ou détail de la carte de fin. */
    private void refreshTimerText() {

        String elapsed = connectedAtNanos > 0
                ? formatElapsed(System.nanoTime() - connectedAtNanos)
                : "";

        boolean showTimer = (state == CallState.CONNECTED || state == CallState.RECONNECTING)
                && !elapsed.isEmpty();
        callTimerLabel.setText(elapsed);
        callTimerLabel.setVisible(showTimer);
        callTimerLabel.setManaged(showTimer);

        boolean showDetail = state.isTerminal() && endDetail != null && !endDetail.isBlank();
        callDetailLabel.setText(showDetail ? endDetail : "");
        callDetailLabel.setVisible(showDetail);
        callDetailLabel.setManaged(showDetail);

        headerStatusLabel.setText(
                state == CallState.CONNECTED && !elapsed.isEmpty()
                        && !(meetingId > 0 && remotes.isEmpty())
                        ? elapsed
                        : state == CallState.RECONNECTING
                        ? "Reconnexion…"
                        : statusText());
    }

    private void updateLocalAvatar() {
        User current = session.getCurrentUser();
        String name = current == null ? "Moi" : displayName(current);
        if (!Objects.equals(localAvatarShownFor, name)) {
            localAvatarShownFor = name;
            localOffAvatar.getChildren().setAll(Avatars.create(name, "avatar-md"));
        }
    }

    private void updateHalos() {

        boolean animate = state.isRinging() && !Motion.isReducedMotion();

        if (animate) {
            if (haloOuterAnimation.getStatus() != Animation.Status.RUNNING) {
                haloOuterAnimation.play();
                haloInnerAnimation.play();
            }
        } else {
            stopHalos();
        }
    }

    private void stopHalos() {
        haloOuterAnimation.stop();
        haloInnerAnimation.stop();
        for (Region ring : List.of(haloOuter, haloInner)) {
            ring.setScaleX(1);
            ring.setScaleY(1);
            ring.setOpacity(0);
        }
        // Mouvement réduit : un halo statique discret remplace l'animation.
        if (state.isRinging() && Motion.isReducedMotion()) {
            haloOuter.setOpacity(0.22);
        }
    }

    // ----- Bandeaux -----

    private void showCallBanner(FeedbackBanner.Type type, String message, String... extraClasses) {
        FeedbackBanner.show(callBanner, callBannerIcon, callBannerLabel, type, message, extraClasses);
    }

    private void hideCallBanner() {
        FeedbackBanner.hide(callBanner);
    }

    // ----- Utilitaires d'interface -----

    private static void setShown(javafx.scene.Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    private static void styleToggle(Button button, boolean off, String iconLiteral, String tip) {
        button.getStyleClass().remove("off");
        if (off) {
            button.getStyleClass().add("off");
        }
        setIcon(button, iconLiteral);
        button.setAccessibleText(tip);
        button.setTooltip(new Tooltip(tip));
    }

    private static void setIcon(Button button, String literal) {
        FontIcon icon = new FontIcon();
        applyIcon(icon, literal);
        button.setGraphic(icon);
    }

    /** Une icône introuvable ne doit jamais empêcher l'écran de se charger. */
    private static void applyIcon(FontIcon icon, String literal) {
        try {
            icon.setIconLiteral(literal);
        } catch (RuntimeException error) {
            System.err.println("[CallsController] Icône introuvable : " + literal);
        }
    }

    private static String formatElapsed(long nanos) {
        long seconds = Math.max(0, nanos / 1_000_000_000L);
        long hours = seconds / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        return hours > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs)
                : String.format(Locale.ROOT, "%02d:%02d", minutes, secs);
    }

    private String durationDetail() {
        return connectedAtNanos > 0
                ? "Durée " + formatElapsed(System.nanoTime() - connectedAtNanos)
                : null;
    }

    // =========================================================
    // DONNÉES D'AFFICHAGE
    // =========================================================

    private boolean isVideoCall() {
        return "VIDEO".equalsIgnoreCase(activeCallType);
    }

    private static String displayName(User user) {
        if (user == null) {
            return "Utilisateur";
        }
        String full = user.getFullName();
        if (full != null && !full.isBlank()) {
            return full;
        }
        String username = user.getUsername();
        return username == null || username.isBlank() ? "Utilisateur" : username;
    }

    private String remoteDisplayName() {
        if (groupTitle != null) {
            return groupTitle;
        }
        if (remoteUser != null) {
            return displayName(remoteUser);
        }
        return remoteUserId > 0 ? "Utilisateur " + remoteUserId : "Correspondant";
    }

    // =========================================================
    // UTILITAIRES JSON
    // =========================================================

    private static String jsonString(
            JsonObject object,
            String key
    ) {

        if (object == null || !object.has(key)) {
            return null;
        }

        JsonElement value = object.get(key);

        return value == null || value.isJsonNull()
                ? null
                : value.getAsString();
    }

    private static long jsonLong(
            JsonObject object,
            String key
    ) {

        String value = jsonString(object, key);

        if (value == null || value.isBlank()) {
            return 0;
        }

        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void onFx(Runnable action) {

        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    private static String rootMessage(Throwable error) {

        Throwable current = error;

        while (current.getCause() != null) {
            current = current.getCause();
        }

        return current.getMessage() == null
                ? "Erreur inconnue."
                : current.getMessage();
    }

    // =========================================================
    // CELLULE DE CONTACT
    // =========================================================

    private final class ContactCell extends ListCell<User> {

        private final HBox root = new HBox(12);
        private final StackPane avatarSlot = new StackPane();
        private final Label nameLabel = new Label();
        private final Label metaLabel = new Label();
        private final Region statusDot = new Region();
        private final Button audioButton = new Button();
        private final Button videoButton = new Button();

        ContactCell() {

            root.prefWidthProperty().bind(contactList.widthProperty().subtract(24));
            root.getStyleClass().add("conversation-cell");
            root.setAlignment(Pos.CENTER_LEFT);

            nameLabel.getStyleClass().add("conversation-name");
            metaLabel.getStyleClass().add("call-contact-meta");
            statusDot.getStyleClass().add("status-dot");

            HBox metaRow = new HBox(6, statusDot, metaLabel);
            metaRow.setAlignment(Pos.CENTER_LEFT);

            VBox text = new VBox(3, nameLabel, metaRow);
            text.setAlignment(Pos.CENTER_LEFT);
            text.setMinWidth(0);

            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);

            audioButton.getStyleClass().addAll("icon-button", "call-contact-action");
            videoButton.getStyleClass().addAll("icon-button", "call-contact-action");
            setIcon(audioButton, "mdi2p-phone");
            setIcon(videoButton, "mdi2v-video");
            audioButton.setAccessibleText("Appel audio");
            videoButton.setAccessibleText("Appel vidéo");
            audioButton.setTooltip(new Tooltip("Appel audio"));
            videoButton.setTooltip(new Tooltip("Appel vidéo"));

            audioButton.setOnAction(e -> {
                User user = getItem();
                if (user != null) {
                    startCall(user, "AUDIO");
                }
            });
            videoButton.setOnAction(e -> {
                User user = getItem();
                if (user != null) {
                    startCall(user, "VIDEO");
                }
            });

            root.getChildren().addAll(avatarSlot, text, spacer, audioButton, videoButton);
        }

        @Override
        protected void updateItem(User user, boolean empty) {

            super.updateItem(user, empty);

            if (empty || user == null) {
                setText(null);
                setGraphic(null);
                return;
            }

            String name = displayName(user);

            avatarSlot.getChildren().setAll(Avatars.create(name, "avatar-md"));
            nameLabel.setText(name);

            boolean online = user.isOnline();
            metaLabel.setText("@" + user.getUsername()
                    + (online ? " · en ligne" : " · hors ligne"));

            statusDot.getStyleClass().removeAll("connected", "disconnected");
            if (online) {
                statusDot.getStyleClass().add("connected");
            }

            root.getStyleClass().remove("offline");
            if (!online) {
                root.getStyleClass().add("offline");
            }

            // Le serveur reste juge de la disponibilité : un contact marqué hors
            // ligne peut s'être connecté depuis la dernière actualisation.
            boolean enabled = canStartCall();
            audioButton.setDisable(!enabled);
            videoButton.setDisable(!enabled);

            setText(null);
            setGraphic(root);
        }
    }

    // =========================================================
    // FERMETURE DU CONTRÔLEUR
    // =========================================================

    @Override
    public void close() {

        if (closed) {
            return;
        }

        closed = true;

        client.removeEventListener(eventListener);
        client.removeDisconnectListener(disconnectListener);
        session.currentUserProperty().removeListener(currentUserListener);

        String callId = activeCallId;
        boolean ringing = incomingCall;

        WebRtcClient oldClient = webRtcClient;
        webRtcClient = null;

        pendingSignals.clear();
        earlyEvents.clear();
        remotes.clear();
        outgoingCallPending = false;

        webRtcStarting = false;
        if (oldClient != null) {
            webRtcExecutor.execute(oldClient::close);
        }
        webRtcExecutor.shutdown();

        clock.stop();
        endedTimer.stop();
        lobbyBannerTimer.stop();
        if (haloOuterAnimation != null) {
            haloOuterAnimation.stop();
            haloInnerAnimation.stop();
        }

        // Ne pas laisser un utilisateur bloqué dans un appel
        // si l'écran est fermé pendant une communication.
        if (callId != null && client.isConnected()) {
            if (ringing) {
                client.rejectCall(callId);
            } else {
                client.endCall(callId);
            }
        }
    }
}
