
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
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Session média WebRTC d'un utilisateur, pour un appel individuel ou de groupe (Mesh).
 *
 * <p>Un seul runtime, un seul microphone et une seule caméra ; un {@link Peer} par
 * participant distant. Un appel individuel est simplement un Mesh à un seul peer.
 *
 * <p>start, addPeer, removePeer, receiveSignal et close sont appelés par CallsController
 * sur son exécuteur WebRTC dédié, jamais sur le thread JavaFX. Les événements d'état,
 * de vidéo et d'erreur sont livrés sur le thread JavaFX.
 */
public final class WebRtcClient implements AutoCloseable {

    public record OutgoingSignal(String signalType, String signalData) { }

    /** Événements de la session ; {@code peerId} est l'identifiant de l'utilisateur distant. */
    public interface Listener {
        void onSignal(long peerId, OutgoingSignal signal);
        void onPeerState(long peerId, PeerState state);
        void onRemoteVideo(long peerId, boolean flowing);
        void onError(String message);
    }

    /** Microphone indisponible (permission refusée, périphérique absent...). */
    public static final class MediaDeviceException extends RuntimeException {
        public MediaDeviceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final VideoView localVideoView;
    private final Listener listener;
    private final Map<Long, Peer> peers = new ConcurrentHashMap<>();

    private volatile WebRtc runtime;
    private volatile LocalCamera localCamera;
    private volatile LocalTrack microphoneTrack;
    private volatile boolean videoCall;
    private volatile boolean closed;

    public WebRtcClient(VideoView localVideoView, Listener listener) {
        this.localVideoView = Objects.requireNonNull(localVideoView);
        this.listener = Objects.requireNonNull(listener);
    }

    /** Ouvre le runtime et les périphériques locaux (une seule fois par appel). */
    public synchronized void start(boolean video) {
        if (closed) {
            throw new IllegalStateException("WebRTC client is already closed");
        }
        if (runtime != null) {
            throw new IllegalStateException("A WebRTC session is already running");
        }
        videoCall = video;

        try {
            // AudioDeviceModule / COM initialization must stay off JavaFX's STA thread.
            runtime = WebRtc.builder()
                    .eventExecutor(Platform::runLater)
                    .errorHandler(error -> reportError("Erreur WebRTC : " + rootMessage(error)))
                    .build();

            // La caméra par défaut est préférée à une résolution imposée, que certains
            // pilotes refusent. Sans caméra, l'appel vidéo reste possible en réception.
            if (video) {
                try {
                    localCamera = runtime.media().camera();
                } catch (RuntimeException cameraError) {
                    System.err.println("[WebRTC] Caméra locale indisponible : "
                            + rootMessage(cameraError));
                }
            }

            try {
                microphoneTrack = runtime.media().microphone();
            } catch (RuntimeException micError) {
                throw new MediaDeviceException(
                        "Microphone indisponible : " + rootMessage(micError), micError);
            }

            LocalCamera camera = localCamera;
            Platform.runLater(() -> {
                if (!closed && camera != null && localCamera == camera) {
                    localVideoView.setVisible(true);
                    camera.onFrame(localVideoView);
                }
            });

        } catch (Throwable error) {
            close();
            if (error instanceof MediaDeviceException deviceError) {
                throw deviceError;
            }
            throw new IllegalStateException("Impossible d'initialiser le moteur WebRTC", error);
        }
    }

    /**
     * Crée la connexion vers un participant et y ajoute les pistes locales partagées.
     * Dans chaque paire, exactement un côté est « polite » : le dernier arrivé.
     */
    public synchronized void addPeer(long peerId, boolean polite, VideoView remoteView) {
        Objects.requireNonNull(remoteView);
        WebRtc current = runtime;
        if (closed || current == null) {
            throw new IllegalStateException("WebRTC session is not started");
        }
        if (peers.containsKey(peerId)) {
            return;
        }

        var options = PeerOptions.builder()
                .iceServer("stun:stun.l.google.com:19302")
                .polite(polite)
                .signaling(message -> sendSignal(peerId, message));

        // Without a local camera track, explicitly negotiate incoming video.
        if (videoCall && localCamera == null) {
            options.receive(MediaKind.VIDEO);
        }

        Peer peer = current.createPeer(options.build());
        peers.put(peerId, peer);
        AtomicBoolean frameSeen = new AtomicBoolean();

        try {
            // Register handlers before adding local tracks / triggering negotiation.
            peer.onTrack(track -> {
                if (!track.isVideo()) {
                    return;
                }
                track.asVideo().onFrame(frame -> {
                    if (peers.get(peerId) != peer) {
                        return;
                    }
                    remoteView.accept(frame);
                    if (frameSeen.compareAndSet(false, true)) {
                        notifyRemoteVideo(peerId, peer, true);
                    }
                });
                track.onMute(muted -> notifyRemoteVideo(peerId, peer, !muted));
            });

            peer.onStateChange(state -> Platform.runLater(() -> {
                if (!closed && peers.get(peerId) == peer) {
                    listener.onPeerState(peerId, state);
                }
            }));

            peer.onError(error -> {
                System.err.println("[WebRTC] Peer " + peerId + " error: " + error);
                reportError("Erreur de négociation WebRTC : " + rootMessage(error));
            });

            peer.addTrack(microphoneTrack);
            if (localCamera != null) {
                peer.addTrack(localCamera);
            }
        } catch (RuntimeException error) {
            removePeer(peerId);
            throw error;
        }
    }

    /** Ferme la connexion d'un participant ; les pistes locales restent ouvertes. */
    public synchronized void removePeer(long peerId) {
        Peer peer = peers.remove(peerId);
        if (peer != null) {
            peer.closeAsync();
        }
    }

    // ---------------------------------------------------------
    // COMMANDES LOCALES (micro / caméra) : valent pour tous les peers
    // ---------------------------------------------------------

    public void setMicrophoneEnabled(boolean enabled) {
        LocalTrack track = microphoneTrack;
        if (track == null || closed) {
            throw new IllegalStateException("Le microphone n'est pas disponible.");
        }
        track.setEnabled(enabled);
    }

    public boolean isMicrophoneEnabled() {
        LocalTrack track = microphoneTrack;
        return track != null && track.isEnabled();
    }

    public void setCameraEnabled(boolean enabled) {
        LocalCamera camera = localCamera;
        if (camera == null || closed) {
            throw new IllegalStateException("La caméra n'est pas disponible.");
        }
        camera.setEnabled(enabled);
    }

    public boolean isCameraEnabled() {
        LocalCamera camera = localCamera;
        return camera != null && camera.isEnabled();
    }

    // ---------------------------------------------------------
    // SIGNALISATION
    // ---------------------------------------------------------

    /** Converts the library's SDP / ICE JSON into the server protocol type. */
    private void sendSignal(long peerId, SignalMessage message) {
        String json = message.toJson();
        JsonObject object = JsonParser.parseString(json).getAsJsonObject();

        // ICE candidate messages have no SDP "type" property.
        String signalType = object.has("type") && !object.get("type").isJsonNull()
                ? object.get("type").getAsString().toUpperCase(Locale.ROOT)
                : "ICE";

        if (!closed) {
            listener.onSignal(peerId, new OutgoingSignal(signalType, json));
        }
    }

    /** Applies an SDP or ICE message from one participant. Ignored if that peer is gone. */
    public void receiveSignal(long peerId, String signalJson) {
        Peer peer = peers.get(peerId);
        if (peer != null && !closed) {
            peer.signal(SignalMessage.fromJson(signalJson));
        }
    }

    public boolean isStarted() {
        return runtime != null && !closed;
    }

    public boolean isLocalVideoAvailable() {
        return localCamera != null;
    }

    // ---------------------------------------------------------
    // UTILITAIRES INTERNES
    // ---------------------------------------------------------

    private void reportError(String message) {
        Platform.runLater(() -> {
            if (!closed) {
                listener.onError(message);
            }
        });
    }

    private void notifyRemoteVideo(long peerId, Peer source, boolean flowing) {
        Platform.runLater(() -> {
            if (!closed && peers.get(peerId) == source) {
                listener.onRemoteVideo(peerId, flowing);
            }
        });
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.toString() : current.getMessage();
    }

    /**
     * Releases the runtime, which closes every peer and local track. CallsController
     * invokes this on its dedicated executor because WebRtc.close() waits for cleanup.
     */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;

        WebRtc oldRuntime = runtime;
        runtime = null;
        peers.clear();
        localCamera = null;
        microphoneTrack = null;

        if (oldRuntime != null) {
            try {
                oldRuntime.close();
            } catch (RuntimeException error) {
                System.err.println("[WebRTC] Erreur pendant la fermeture : " + rootMessage(error));
            }
        }
    }
}
