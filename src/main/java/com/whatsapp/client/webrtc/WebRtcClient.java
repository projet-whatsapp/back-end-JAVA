
package com.whatsapp.client.webrtc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dev.onvoid.webrtc.client.LocalCamera;
import dev.onvoid.webrtc.client.LocalTrack;
import dev.onvoid.webrtc.client.MediaKind;
import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.PeerState;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.WebRtc;
import dev.onvoid.webrtc.client.javafx.VideoView;

import javafx.application.Platform;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * WebRTC client for one-to-one audio and video calls.
 * All methods that create or operate on native WebRTC objects are invoked by
 * CallsController on its dedicated WebRTC executor, never on the JavaFX thread.
 *
 * Les écouteurs ajoutés pour l'interface (état du peer, vidéo distante,
 * erreurs) sont toujours appelés sur le thread JavaFX.
 */
public final class WebRtcClient implements AutoCloseable {

    public record OutgoingSignal(String signalType, String signalData) { }

    /** Microphone indisponible (permission refusée, périphérique absent...). */
    public static final class MediaDeviceException extends RuntimeException {
        public MediaDeviceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private volatile WebRtc runtime;
    private volatile Peer peer;

    private final VideoView localVideoView;
    private final VideoView remoteVideoView;
    private final Consumer<OutgoingSignal> signalSender;
    private final Consumer<String> statusListener;

    private volatile Consumer<String> errorListener;
    private volatile Consumer<PeerState> stateListener;
    private volatile Consumer<Boolean> remoteVideoListener;

    private volatile LocalCamera localCamera;
    private volatile LocalTrack microphoneTrack;
    private volatile boolean closed;
    private volatile boolean localVideoAvailable;

    private final AtomicBoolean remoteFrameSeen = new AtomicBoolean(false);

    public WebRtcClient(
            VideoView localVideoView,
            VideoView remoteVideoView,
            Consumer<OutgoingSignal> signalSender,
            Consumer<String> statusListener
    ) {
        this.localVideoView = Objects.requireNonNull(localVideoView);
        this.remoteVideoView = Objects.requireNonNull(remoteVideoView);
        this.signalSender = Objects.requireNonNull(signalSender);
        this.statusListener = Objects.requireNonNull(statusListener);
    }

    // ---------------------------------------------------------
    // ÉCOUTEURS POUR L'INTERFACE (à enregistrer avant start())
    // ---------------------------------------------------------

    /** Erreurs WebRTC à afficher à l'utilisateur. Sans écouteur : statusListener. */
    public void setErrorListener(Consumer<String> listener) {
        this.errorListener = listener;
    }

    /** Changements d'état réels de la connexion média (PeerState). */
    public void setStateListener(Consumer<PeerState> listener) {
        this.stateListener = listener;
    }

    /**
     * true quand des images distantes arrivent réellement (première image
     * décodée ou piste démutée), false quand la piste distante est mutée.
     */
    public void setRemoteVideoListener(Consumer<Boolean> listener) {
        this.remoteVideoListener = listener;
    }

    /**
     * Starts a new media session.
     * Exactly one peer must be polite: the callee is created with polite=true.
     */
    public synchronized void start(boolean videoCall, boolean polite) {
        if (closed) {
            throw new IllegalStateException("WebRTC client is already closed");
        }
        if (runtime != null || peer != null) {
            throw new IllegalStateException("A WebRTC session is already running");
        }

        try {
            // AudioDeviceModule / COM initialization must stay off JavaFX's STA thread.
            runtime = WebRtc.builder()
                    .eventExecutor(Platform::runLater)
                    .errorHandler(error -> reportError(
                            "Erreur WebRTC : " + rootMessage(error)))
                    .build();

            /*
             * Open the camera before creating the peer. If Windows refuses a
             * second process/window access to the physical camera, we know that
             * this peer must explicitly request a receive-only video transceiver.
             * The default camera capabilities are preferred over hard-coded
             * 640x480@20 constraints, which may not be supported by every driver.
             */
            LocalCamera camera = null;
            if (videoCall) {
                try {
                    camera = runtime.media().camera();
                    localCamera = camera;
                    localVideoAvailable = true;
                } catch (RuntimeException cameraError) {
                    localCamera = null;
                    localVideoAvailable = false;
                    System.err.println("[WebRTC] Caméra locale indisponible : "
                            + rootMessage(cameraError));
                }
            }

            var peerOptions = PeerOptions.builder()
                    .iceServer("stun:stun.l.google.com:19302")
                    .polite(polite)
                    .signaling(this::sendSignal);

            // Without a local camera track, explicitly negotiate incoming video.
            if (videoCall && camera == null) {
                peerOptions.receive(MediaKind.VIDEO);
            }

            peer = runtime.createPeer(peerOptions.build());

            // Register handlers before adding local tracks / triggering negotiation.
            peer.onTrack(track -> {
                if (track.isVideo()) {
                    // Le VideoView reste le consommateur des images ; on observe
                    // seulement l'arrivée de la première image réelle.
                    track.asVideo().onFrame(frame -> {
                        remoteVideoView.accept(frame);
                        if (remoteFrameSeen.compareAndSet(false, true)) {
                            notifyRemoteVideo(true);
                        }
                    });
                    track.onMute(muted -> notifyRemoteVideo(!muted));
                    remoteVideoView.setVisible(true);
                    statusListener.accept("Piste vidéo distante reçue.");
                }
            });

            peer.onStateChange(state -> {
                statusListener.accept("Connexion média : " + state);
                if (state == PeerState.FAILED) {
                    System.err.println("[WebRTC] Peer connection state FAILED");
                }
                Consumer<PeerState> listener = stateListener;
                if (listener != null) {
                    Platform.runLater(() -> listener.accept(state));
                }
            });

            peer.onError(error -> {
                System.err.println("[WebRTC] Peer error: " + error);
                reportError("Erreur de négociation WebRTC : " + rootMessage(error));
            });

            // Microphone is used for audio-only and audio/video calls.
            LocalTrack microphone;
            try {
                microphone = runtime.media().microphone();
            } catch (RuntimeException micError) {
                throw new MediaDeviceException(
                        "Microphone indisponible : " + rootMessage(micError), micError);
            }
            microphoneTrack = microphone;
            peer.addTrack(microphone);

            if (camera != null) {
                peer.addTrack(camera);
                LocalCamera cameraForView = camera;
                Platform.runLater(() -> {
                    if (!closed && localCamera == cameraForView) {
                        localVideoView.setVisible(true);
                        cameraForView.onFrame(localVideoView);
                    }
                });
            } else {
                Platform.runLater(() -> localVideoView.setVisible(false));
                if (videoCall) {
                    statusListener.accept(
                            "Webcam indisponible sur cette fenêtre. "
                                    + "Réception vidéo distante activée."
                    );
                }
            }

            statusListener.accept(videoCall
                    ? (localVideoAvailable
                    ? "WebRTC vidéo initialisé. Établissement de la connexion..."
                    : "WebRTC initialisé en réception vidéo seule.")
                    : "WebRTC audio initialisé. Établissement de la connexion...");

        } catch (Throwable error) {
            close();
            if (error instanceof MediaDeviceException deviceError) {
                throw deviceError;
            }
            throw new IllegalStateException(
                    "Impossible d'initialiser le moteur WebRTC", error);
        }
    }

    // ---------------------------------------------------------
    // COMMANDES LOCALES (micro / caméra)
    // ---------------------------------------------------------

    /** Active ou coupe l'envoi du microphone (LocalTrack.setEnabled). */
    public void setMicrophoneEnabled(boolean enabled) {
        LocalTrack track = microphoneTrack;
        if (track == null || closed) {
            throw new IllegalStateException("Le microphone n'est pas disponible.");
        }
        track.setEnabled(enabled);
    }

    /** État réel de la piste micro locale. */
    public boolean isMicrophoneEnabled() {
        LocalTrack track = microphoneTrack;
        return track != null && track.isEnabled();
    }

    /** Active ou coupe l'envoi de la caméra (LocalTrack.setEnabled). */
    public void setCameraEnabled(boolean enabled) {
        LocalCamera camera = localCamera;
        if (camera == null || closed) {
            throw new IllegalStateException("La caméra n'est pas disponible.");
        }
        camera.setEnabled(enabled);
    }

    /** État réel de la piste caméra locale (false si indisponible). */
    public boolean isCameraEnabled() {
        LocalCamera camera = localCamera;
        return camera != null && camera.isEnabled();
    }

    /** État courant du peer, ou null si le peer n'existe pas encore. */
    public PeerState peerState() {
        Peer currentPeer = peer;
        return currentPeer == null ? null : currentPeer.state();
    }

    // ---------------------------------------------------------
    // SIGNALISATION
    // ---------------------------------------------------------

    /** Converts the library's SDP / ICE JSON into the server protocol type. */
    private void sendSignal(SignalMessage message) {
        String json = message.toJson();
        JsonObject object = JsonParser.parseString(json).getAsJsonObject();

        String signalType;
        if (object.has("type") && !object.get("type").isJsonNull()) {
            signalType = object.get("type").getAsString()
                    .toUpperCase(Locale.ROOT);
        } else {
            // ICE candidate messages have no SDP "type" property.
            signalType = "ICE";
        }

        signalSender.accept(new OutgoingSignal(signalType, json));
    }

    /** Applies an SDP or ICE message received through the TCP signaling server. */
    public void receiveSignal(String signalJson) {
        Peer currentPeer = peer;
        if (currentPeer == null || closed) {
            throw new IllegalStateException("WebRTC peer is not initialized");
        }
        currentPeer.signal(SignalMessage.fromJson(signalJson));
    }

    public boolean isStarted() {
        return runtime != null && peer != null && !closed;
    }

    public boolean isLocalVideoAvailable() {
        return localVideoAvailable;
    }

    // ---------------------------------------------------------
    // UTILITAIRES INTERNES
    // ---------------------------------------------------------

    private void reportError(String message) {
        Consumer<String> listener = errorListener;
        if (listener != null) {
            Platform.runLater(() -> listener.accept(message));
        } else {
            statusListener.accept(message);
        }
    }

    private void notifyRemoteVideo(boolean flowing) {
        Consumer<Boolean> listener = remoteVideoListener;
        if (listener != null) {
            Platform.runLater(() -> listener.accept(flowing));
        }
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.toString() : current.getMessage();
    }

    /**
     * Releases the runtime and its peers/tracks. CallsController invokes this
     * on its dedicated executor because WebRtc.close() waits for native cleanup.
     */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;

        WebRtc oldRuntime = runtime;
        runtime = null;
        peer = null;
        localCamera = null;
        microphoneTrack = null;
        localVideoAvailable = false;
        remoteFrameSeen.set(false);

        if (oldRuntime != null) {
            try {
                oldRuntime.close();
            } catch (RuntimeException error) {
                System.err.println("[WebRTC] Erreur pendant la fermeture : "
                        + rootMessage(error));
            }
        }

        Platform.runLater(() -> {
            localVideoView.setVisible(false);
            remoteVideoView.setVisible(false);
        });
        statusListener.accept("Ressources WebRTC libérées.");
    }
}
