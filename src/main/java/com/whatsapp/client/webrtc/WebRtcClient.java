package com.whatsapp.client.webrtc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dev.onvoid.webrtc.client.MediaKind;
import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.WebRtc;
import dev.onvoid.webrtc.client.LocalCamera;
import dev.onvoid.webrtc.client.javafx.VideoView;

import javafx.application.Platform;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * WebRTC client for one-to-one audio and video calls.
 * All methods that create or operate on native WebRTC objects are invoked by
 * CallsController on its dedicated WebRTC executor, never on the JavaFX thread.
 */
public final class WebRtcClient implements AutoCloseable {

    public record OutgoingSignal(String signalType, String signalData) { }

    private volatile WebRtc runtime;
    private volatile Peer peer;

    private final VideoView localVideoView;
    private final VideoView remoteVideoView;
    private final Consumer<OutgoingSignal> signalSender;
    private final Consumer<String> statusListener;

    private volatile LocalCamera localCamera;
    private volatile boolean closed;
    private volatile boolean localVideoAvailable;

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
                    .errorHandler(error -> statusListener.accept(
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
                    track.asVideo().onFrame(remoteVideoView);
                    remoteVideoView.setVisible(true);
                    statusListener.accept("Piste vidéo distante reçue.");
                }
            });

            peer.onStateChange(state -> {
                statusListener.accept("Connexion média : " + state);
                if ("FAILED".equalsIgnoreCase(String.valueOf(state))) {
                    System.err.println("[WebRTC] Peer connection state FAILED");
                }
            });

            peer.onError(error -> {
                System.err.println("[WebRTC] Peer error: " + error);
                statusListener.accept("Erreur de négociation WebRTC : "
                        + rootMessage(error));
            });

            // Microphone is used for audio-only and audio/video calls.
            peer.addTrack(runtime.media().microphone());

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
            throw new IllegalStateException(
                    "Impossible d'initialiser le moteur WebRTC", error);
        }
    }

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
        localVideoAvailable = false;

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
