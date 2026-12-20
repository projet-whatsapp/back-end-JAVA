package com.whatsapp.controller;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.whatsapp.client.ChatClient;
import com.whatsapp.client.webrtc.WebRtcClient;
import com.whatsapp.client.webrtc.WebRtcClient.OutgoingSignal;
import com.whatsapp.model.User;
import com.whatsapp.protocol.Protocol.Envelope;
import com.whatsapp.ui.ChatSession;

import dev.onvoid.webrtc.client.javafx.VideoView;

import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class CallsController implements AutoCloseable {

    @FXML private ComboBox<User> recipientSelector;
    @FXML private Label signedInUserLabel;
    @FXML private Label callStatusLabel;

    @FXML private Button refreshUsersButton;
    @FXML private Button audioCallButton;
    @FXML private Button videoCallButton;
    @FXML private Button acceptCallButton;
    @FXML private Button rejectCallButton;
    @FXML private Button endCallButton;

    @FXML private HBox videoContainer;
    @FXML private VideoView localVideoView;
    @FXML private VideoView remoteVideoView;

    private final ChatSession session = ChatSession.getInstance();
    private final ChatClient client = session.getClient();

    // L'écran Appels est préchargé avant l'écran Messages pour recevoir les
    // invitations. Il doit donc suivre la sélection de compte effectuée ensuite
    // dans Messages et recharger la liste quand la session devient disponible.
    private final ChangeListener<User> currentUserListener =
            (observable, oldUser, newUser) -> onFx(() -> {
                updateUserLabel();

                if (newUser == null) {
                    recipientSelector.getItems().clear();
                    recipientSelector.getSelectionModel().clearSelection();
                    setStatus("Connecte-toi et sélectionne ton compte depuis Messages.");
                    updateControls();
                    return;
                }

                if (client.isConnected()) {
                    refreshUsers();
                } else {
                    setStatus("Compte sélectionné. En attente de la connexion au serveur…");
                    updateControls();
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
            setStatus("Erreur lors du traitement d'un événement d'appel. Consulte la console.");
        }
    });

    private final Queue<String> pendingSignals = new ArrayDeque<>();

    private String activeCallId;
    private String activeCallType;

    private long remoteUserId;

    private boolean incomingCall;
    private boolean outgoingCallPending;
    private String pendingAcceptedCallId;
    private boolean closed;

    private WebRtcClient webRtcClient;
    private boolean webRtcStarting;

    // WebRTC (notamment AudioDeviceModule sous Windows) ne doit pas être
    // initialisé sur le JavaFX Application Thread, qui utilise COM en STA.
    // Un seul thread conserve aussi l’ordre start -> signal -> close.
    private final ExecutorService webRtcExecutor =
            Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "whatsapp-webrtc");
                thread.setDaemon(true);
                return thread;
            });

    @FXML
    private void initialize() {

        recipientSelector.setCellFactory(list -> userCell());
        recipientSelector.setButtonCell(userCell());

        recipientSelector.getSelectionModel()
                .selectedItemProperty()
                .addListener((observable, oldValue, newValue) ->
                        updateControls()
                );

        localVideoView.setMirrored(true);

        client.addEventListener(eventListener);
        session.currentUserProperty().addListener(currentUserListener);

        updateUserLabel();
        updateControls();
        refreshUsers();
    }

    // ---------------------------------------------------------
    // UTILISATEURS
    // ---------------------------------------------------------

    @FXML
    private void refreshUsers() {

        if (!client.isConnected()) {
            setStatus(
                    "Serveur non connecté. Connecte-toi depuis Messages."
            );
            updateControls();
            return;
        }

        refreshUsersButton.setDisable(true);

        client.listUsers().whenComplete((users, error) ->
                onFx(() -> {

                    refreshUsersButton.setDisable(false);

                    if (error != null) {
                        setStatus(
                                "Impossible de charger les utilisateurs : "
                                        + rootMessage(error)
                        );
                        return;
                    }

                    User current = session.getCurrentUser();

                    List<User> available = users.stream()
                            .filter(user ->
                                    current == null
                                            || user.getId() != current.getId()
                            )
                            .toList();

                    recipientSelector.getItems().setAll(available);

                    if (!available.isEmpty()) {
                        recipientSelector.getSelectionModel()
                                .selectFirst();
                    }

                    updateUserLabel();

                    if (current == null) {
                        setStatus(
                                "Sélectionne d'abord ton compte dans Messages."
                        );
                    } else if (available.isEmpty()) {
                        setStatus(
                                "Aucun autre utilisateur dans la base de données."
                        );
                    } else {
                        setStatus(
                                "Prêt. Choisis un utilisateur pour appeler."
                        );
                    }

                    updateControls();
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

    // ---------------------------------------------------------
    // DÉMARRER UN APPEL
    // ---------------------------------------------------------

    @FXML
    private void startAudioCall() {
        startCall("AUDIO");
    }

    @FXML
    private void startVideoCall() {
        startCall("VIDEO");
    }

    private void startCall(String type) {

        User current = session.getCurrentUser();
        User recipient = recipientSelector.getValue();

        if (current == null) {
            setStatus(
                    "Aucun compte sélectionné. Connecte-toi depuis Messages."
            );
            return;
        }

        if (!client.isConnected()) {
            setStatus("Le client n'est pas connecté au serveur.");
            return;
        }

        if (recipient == null) {
            setStatus("Choisis un destinataire.");
            return;
        }

        if (activeCallId != null || outgoingCallPending) {
            setStatus("Un appel est déjà en cours ou en préparation.");
            return;
        }

        outgoingCallPending = true;
        remoteUserId = recipient.getId();
        activeCallType = type;

        setStatus(
                "Démarrage de l'appel " + type.toLowerCase() + "..."
        );

        updateControls();

        client.startCall(remoteUserId, type)
                .whenComplete((result, error) ->
                        onFx(() -> {
                            outgoingCallPending = false;

                            if (error != null) {
                                setStatus(
                                        "Impossible de démarrer l'appel : "
                                                + rootMessage(error)
                                );

                                clearCall();
                                return;
                            }

                            activeCallId = jsonString(result, "callId");

                            if (activeCallId == null
                                    || activeCallId.isBlank()) {

                                setStatus(
                                        "Le serveur n'a pas retourné de callId."
                                );

                                clearCall();
                                return;
                            }

                            incomingCall = false;

                            setStatus(
                                    "Appel " + type.toLowerCase()
                                            + " envoyé à @"
                                            + recipient.getUsername()
                                            + ". En attente de réponse."
                            );

                            updateControls();

                            // CALL_ACCEPTED peut arriver avant la réponse START_CALL
                            // si le destinataire accepte très rapidement.
                            if (Objects.equals(pendingAcceptedCallId, activeCallId)) {
                                pendingAcceptedCallId = null;
                                setStatus("Appel accepté. Initialisation WebRTC...");
                                startWebRtc(false);
                            } else {
                                pendingAcceptedCallId = null;
                            }
                        })
                );
    }

    // ---------------------------------------------------------
    // ACCEPTER UN APPEL
    // ---------------------------------------------------------

    @FXML
    private void acceptIncomingCall() {

        if (activeCallId == null || !incomingCall) {
            return;
        }

        String callId = activeCallId;

        acceptCallButton.setDisable(true);

        client.acceptCall(callId)
                .whenComplete((result, error) ->
                        onFx(() -> {

                            if (error != null) {
                                setStatus(
                                        "Impossible d'accepter l'appel : "
                                                + rootMessage(error)
                                );

                                clearCall();
                                return;
                            }

                            incomingCall = false;

                            setStatus(
                                    "Appel accepté. Initialisation du média..."
                            );

                            // Le destinataire est le participant poli.
                            startWebRtc(true);

                            updateControls();
                        })
                );
    }

    // ---------------------------------------------------------
    // REFUSER UN APPEL
    // ---------------------------------------------------------

    @FXML
    private void rejectIncomingCall() {

        if (activeCallId == null || !incomingCall) {
            return;
        }

        String callId = activeCallId;

        rejectCallButton.setDisable(true);

        client.rejectCall(callId)
                .whenComplete((result, error) ->
                        onFx(() -> {

                            if (error != null) {
                                setStatus(
                                        "Impossible de refuser l'appel : "
                                                + rootMessage(error)
                                );
                            } else {
                                setStatus("Appel refusé.");
                            }

                            clearCall();
                        })
                );
    }

    // ---------------------------------------------------------
    // TERMINER UN APPEL
    // ---------------------------------------------------------

    @FXML
    private void endCurrentCall() {

        if (activeCallId == null) {
            return;
        }

        String callId = activeCallId;

        endCallButton.setDisable(true);

        client.endCall(callId)
                .whenComplete((result, error) ->
                        onFx(() -> {

                            if (error != null) {
                                setStatus(
                                        "Impossible de terminer l'appel : "
                                                + rootMessage(error)
                                );
                            } else {
                                setStatus("Appel terminé.");
                            }

                            clearCall();
                        })
                );
    }

    // ---------------------------------------------------------
    // INITIALISATION WEBRTC
    // ---------------------------------------------------------

    private void startWebRtc(boolean polite) {

        if (activeCallId == null || remoteUserId <= 0) {
            setStatus("Impossible d'initialiser WebRTC : participant manquant.");
            return;
        }

        if (webRtcClient != null || webRtcStarting) {
            return;
        }

        final String callId = activeCallId;
        final long targetUserId = remoteUserId;
        final boolean videoCall = "VIDEO".equalsIgnoreCase(activeCallType);

        videoContainer.setVisible(videoCall);
        videoContainer.setManaged(videoCall);
        localVideoView.setVisible(false);
        remoteVideoView.setVisible(videoCall);

        WebRtcClient created = new WebRtcClient(
                localVideoView,
                remoteVideoView,
                signal -> sendWebRtcSignal(callId, targetUserId, signal),
                message -> onFx(() -> setStatus(message))
        );

        webRtcClient = created;
        webRtcStarting = true;
        setStatus("Initialisation du moteur WebRTC...");

        // Le constructeur WebRtc.builder().build() crée le module audio natif.
        // Il doit donc être exécuté hors du thread JavaFX (COM STA sous Windows).
        webRtcExecutor.execute(() -> {
            try {
                created.start(videoCall, polite);

                onFx(() -> {
                    if (closed || webRtcClient != created) {
                        return; // clearCall/close a déjà programmé sa fermeture.
                    }

                    webRtcStarting = false;
                    if (videoCall && !created.isLocalVideoAvailable()) {
                        setStatus("WebRTC initialisé. Webcam occupée par l'autre fenêtre : "
                                + "tu peux recevoir sa vidéo, mais ta caméra locale est désactivée.");
                    } else {
                        setStatus("Moteur WebRTC initialisé. Établissement de la connexion...");
                    }

                    // Les signaux reçus pendant le démarrage sont ajoutés après
                    // start sur le même executor : l'ordre est ainsi conservé.
                    while (!pendingSignals.isEmpty()) {
                        String signal = pendingSignals.poll();
                        webRtcExecutor.execute(() -> receiveSignalSafely(created, signal));
                    }
                });
            } catch (Throwable error) {
                onFx(() -> {
                    if (webRtcClient == created) {
                        webRtcStarting = false;
                        String message = "Erreur d'initialisation WebRTC : " + rootMessage(error);
                        abortCallOnServer(callId, message);
                    }
                });
            }
        });
    }

    private void receiveSignalSafely(WebRtcClient target, String signal) {
        try {
            target.receiveSignal(signal);
        } catch (Exception error) {
            onFx(() -> setStatus(
                    "Erreur lors du traitement du signal WebRTC : " + rootMessage(error)
            ));
        }
    }

    // ---------------------------------------------------------
    // ENVOI DES SIGNAUX WEBRTC
    // ---------------------------------------------------------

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
                    onFx(() -> setStatus(
                            "Erreur d'envoi du signal WebRTC : "
                                    + rootMessage(error)
                    ));
                }
            });

        } catch (Exception e) {

            onFx(() -> setStatus(
                    "Signal WebRTC invalide : " + rootMessage(e)
            ));
        }
    }

    // ---------------------------------------------------------
    // ÉVÉNEMENTS DU SERVEUR
    // ---------------------------------------------------------

    private void handleServerEvent(Envelope event) {

        if (closed || event == null || event.type() == null) {
            return;
        }

        JsonObject payload =
                event.payload() != null && event.payload().isJsonObject()
                        ? event.payload().getAsJsonObject()
                        : new JsonObject();

        String eventCallId = jsonString(payload, "callId");

        switch (event.type()) {

            case "INCOMING_CALL" -> {

                if (activeCallId != null || eventCallId == null) {
                    return;
                }

                activeCallId = eventCallId;
                incomingCall = true;

                activeCallType = jsonString(payload, "callType");

                remoteUserId = jsonLong(payload, "callerId");

                if (remoteUserId <= 0) {
                    setStatus(
                            "Appel entrant invalide : identifiant de l'appelant manquant."
                    );

                    clearCall();
                    return;
                }

                boolean videoCall =
                        "VIDEO".equalsIgnoreCase(activeCallType);

                videoContainer.setVisible(videoCall);
                videoContainer.setManaged(videoCall);
                localVideoView.setVisible(false);
                remoteVideoView.setVisible(videoCall);

                setStatus(
                        "Appel " + (activeCallType == null
                                ? "entrant"
                                : activeCallType.toLowerCase())
                                + " reçu de l'utilisateur "
                                + remoteUserId
                                + ". Tu peux accepter ou refuser."
                );

                updateControls();
            }

            case "CALL_ACCEPTED" -> {

                // Le serveur peut notifier le caller avant que sa requête
                // START_CALL ne lui ait retourné le callId.
                if (activeCallId == null && outgoingCallPending && eventCallId != null) {
                    pendingAcceptedCallId = eventCallId;
                    return;
                }

                if (!Objects.equals(activeCallId, eventCallId)) {
                    return;
                }

                if (!incomingCall && webRtcClient == null && !webRtcStarting) {
                    setStatus("L'autre utilisateur a accepté. Initialisation WebRTC...");
                    startWebRtc(false);
                }

                updateControls();
            }

            case "CALL_REJECTED" -> {

                if (Objects.equals(activeCallId, eventCallId)) {
                    setStatus("L'autre utilisateur a refusé l'appel.");
                    clearCall();
                }
            }

            case "CALL_ENDED" -> {

                if (Objects.equals(activeCallId, eventCallId)) {
                    setStatus("L'appel a été terminé.");
                    clearCall();
                }
            }

            case "CALL_PARTICIPANT_LEFT" -> {

                if (Objects.equals(activeCallId, eventCallId)) {
                    setStatus(
                            "L'autre participant a quitté l'appel."
                    );

                    // Nous gérons ici uniquement les appels individuels.
                    clearCall();
                }
            }

            case "RTC_SIGNAL" -> handleRtcSignal(payload, eventCallId);

            default -> {
                // Les autres événements ne concernent pas cet écran.
            }
        }
    }

    // ---------------------------------------------------------
    // RÉCEPTION DES SIGNAUX WEBRTC
    // ---------------------------------------------------------

    private void handleRtcSignal(
            JsonObject payload,
            String eventCallId
    ) {

        if (!Objects.equals(activeCallId, eventCallId)) {
            return;
        }

        long senderId = jsonLong(payload, "senderId");

        if (senderId != remoteUserId) {
            setStatus(
                    "Signal WebRTC ignoré : expéditeur inattendu."
            );
            return;
        }

        JsonElement signalData = payload.get("signalData");

        if (signalData == null
                || signalData.isJsonNull()
                || !signalData.isJsonObject()) {

            setStatus("Signal WebRTC reçu avec un format invalide.");
            return;
        }

        String signalJson = signalData.toString();

        try {

            WebRtcClient current = webRtcClient;
            if (current == null || webRtcStarting || !current.isStarted()) {
                // Le signal peut arriver avant la fin de l'initialisation du Peer.
                pendingSignals.offer(signalJson);
                return;
            }

            // Les opérations natives restent sérialisées sur le thread dédié.
            webRtcExecutor.execute(() -> receiveSignalSafely(current, signalJson));

        } catch (Exception e) {

            setStatus(
                    "Erreur lors du traitement du signal WebRTC : "
                            + rootMessage(e)
            );
        }
    }

    // ---------------------------------------------------------
    // FERMETURE ET NETTOYAGE
    // ---------------------------------------------------------

    /**
     * Libère aussi la salle côté serveur lorsqu'un moteur média échoue.
     * Sans cet appel, CallManager considère encore les deux utilisateurs occupés,
     * ce qui empêche de rappeler sans redémarrer les applications.
     */
    private void abortCallOnServer(String callId, String reason) {
        if (callId == null || callId.isBlank() || !client.isConnected()) {
            clearCall();
            setStatus(reason);
            return;
        }

        client.endCall(callId).whenComplete((result, error) -> onFx(() -> {
            if (Objects.equals(activeCallId, callId)) {
                clearCall();
                setStatus(error == null
                        ? reason + " L'appel a été annulé côté serveur."
                        : reason + " Le serveur n'a pas confirmé la fermeture : " + rootMessage(error));
            }
        }));
    }

    private void clearCall() {

        WebRtcClient oldClient = webRtcClient;

        webRtcClient = null;

        activeCallId = null;
        activeCallType = null;
        remoteUserId = 0;

        incomingCall = false;
        outgoingCallPending = false;
        pendingAcceptedCallId = null;

        pendingSignals.clear();

        videoContainer.setVisible(false);
        videoContainer.setManaged(false);
        localVideoView.setVisible(false);
        remoteVideoView.setVisible(false);

        webRtcStarting = false;
        if (oldClient != null) {
            webRtcExecutor.execute(oldClient::close);
        }

        updateControls();
    }

    // ---------------------------------------------------------
    // INTERFACE
    // ---------------------------------------------------------

    private void updateControls() {

        boolean connected = client.isConnected();
        boolean hasUser = session.getCurrentUser() != null;
        boolean hasCall = activeCallId != null;

        boolean canStart =
                connected
                        && hasUser
                        && !hasCall
                        && !outgoingCallPending
                        && recipientSelector.getValue() != null;

        audioCallButton.setDisable(!canStart);
        videoCallButton.setDisable(!canStart);

        refreshUsersButton.setDisable(!connected);

        recipientSelector.setDisable(hasCall || outgoingCallPending);

        boolean canAnswer = hasCall && incomingCall;
        boolean canHangUp = hasCall && !incomingCall;

        acceptCallButton.setVisible(canAnswer);
        acceptCallButton.setManaged(canAnswer);
        // Important : setDisable(true) est utilisé pendant la requête réseau.
        // Il faut impérativement réactiver le bouton à la prochaine invitation.
        acceptCallButton.setDisable(!canAnswer);

        rejectCallButton.setVisible(canAnswer);
        rejectCallButton.setManaged(canAnswer);
        rejectCallButton.setDisable(!canAnswer);

        endCallButton.setVisible(canHangUp);
        endCallButton.setManaged(canHangUp);
        endCallButton.setDisable(!canHangUp);
    }

    private void setStatus(String message) {

        if (callStatusLabel == null) {
            return;
        }

        callStatusLabel.setText(
                message == null || message.isBlank()
                        ? "Aucun appel en cours."
                        : message
        );
    }

    // ---------------------------------------------------------
    // UTILITAIRES JSON
    // ---------------------------------------------------------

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

    private static ListCell<User> userCell() {

        return new ListCell<>() {

            @Override
            protected void updateItem(User user, boolean empty) {

                super.updateItem(user, empty);

                setText(
                        empty || user == null
                                ? null
                                : "@" + user.getUsername()
                                + (user.isOnline()
                                ? " · en ligne"
                                : " · hors ligne")
                );
            }
        };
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

    // ---------------------------------------------------------
    // FERMETURE DU CONTRÔLEUR
    // ---------------------------------------------------------

    @Override
    public void close() {

        if (closed) {
            return;
        }

        closed = true;

        client.removeEventListener(eventListener);
        session.currentUserProperty().removeListener(currentUserListener);

        String callId = activeCallId;

        WebRtcClient oldClient = webRtcClient;
        webRtcClient = null;

        pendingSignals.clear();
        outgoingCallPending = false;
        pendingAcceptedCallId = null;

        webRtcStarting = false;
        if (oldClient != null) {
            webRtcExecutor.execute(oldClient::close);
        }
        webRtcExecutor.shutdown();

        // Ne pas laisser un utilisateur bloqué dans un appel
        // si l'écran est fermé pendant une communication.
        if (callId != null && client.isConnected()) {
            client.endCall(callId);
        }
    }
}
