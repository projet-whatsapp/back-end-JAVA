package com.whatsapp.ui;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.layout.HBox;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.util.Duration;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Voice message player: play / pause / resume, seek bar and time label.
 * All methods must be called on the JavaFX thread.
 */
public final class VoiceMessageView extends HBox {

    private static final String PLAY = "▶";
    private static final String PAUSE = "Ⅱ";

    /** Only one voice message plays at a time. */
    private static VoiceMessageView active;

    private final long attachmentId;
    private final long fallbackDurationMs;
    private final Function<Long, CompletableFuture<Path>> loader;
    private final Consumer<Throwable> errorHandler;

    private final Button playButton = new Button(PLAY);
    private final Slider progress = new Slider(0, 1, 0);
    private final Label timeLabel = new Label();

    private MediaPlayer player;
    private boolean loading;
    private boolean disposed;
    private boolean updatingSlider;

    /**
     * @param attachmentId       id passed to the loader
     * @param durationMs         duration shown before the audio is loaded
     * @param loader             returns the local audio file for an attachment id
     * @param errorHandler       called (on the FX thread) when loading or playback fails
     */
    public VoiceMessageView(
            long attachmentId,
            long durationMs,
            Function<Long, CompletableFuture<Path>> loader,
            Consumer<Throwable> errorHandler
    ) {
        this.attachmentId = attachmentId;
        this.fallbackDurationMs = Math.max(0, durationMs);
        this.loader = loader;
        this.errorHandler = errorHandler;

        getStyleClass().add("voice-player");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(8);
        setMinWidth(142);
        setPrefWidth(240);
        setMaxWidth(260);
        playButton.setTooltip(new javafx.scene.control.Tooltip("Play or pause voice message"));

        playButton.getStyleClass().add("voice-play-button");
        playButton.setAccessibleText("Play or pause voice message");
        playButton.setOnAction(event -> togglePlayback());

        progress.getStyleClass().add("voice-slider");
        progress.setPrefWidth(166);
        progress.setMaxWidth(205);
        progress.setMinWidth(48);
        progress.setDisable(true); // enabled once the audio is loaded
        progress.setAccessibleText("Voice message position");

        progress.valueProperty().addListener((observable, oldValue, newValue) -> {
            if (!updatingSlider && !progress.isValueChanging()) {
                seekToSlider();
            }
        });

        progress.valueChangingProperty().addListener((observable, was, now) -> {
            if (!now) {
                seekToSlider();
            }
        });

        timeLabel.getStyleClass().add("voice-time");
        timeLabel.setText("0:00 / " + clock(fallbackDurationMs));

        var timeline = new javafx.scene.layout.VBox(2, progress, timeLabel);
        timeline.setMinWidth(86);
        timeline.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(timeline, javafx.scene.layout.Priority.ALWAYS);
        getChildren().addAll(playButton, timeline);
    }

    // ------------------------------------------------------------ playback

    private void togglePlayback() {

        if (disposed || loading) return;

        if (player == null) {
            load();
            return;
        }

        if (player.getStatus() == MediaPlayer.Status.PLAYING) {
            pause();
        } else {
            play();
        }
    }

    private void load() {

        loading = true;
        playButton.setDisable(true);
        playButton.setText("…");

        CompletableFuture<Path> future;

        try {
            future = loader.apply(attachmentId);

        } catch (RuntimeException exception) {
            future = CompletableFuture.failedFuture(exception);
        }

        future.whenComplete((path, error) -> Platform.runLater(() -> {

            loading = false;
            playButton.setDisable(false);

            if (disposed) return;

            if (error != null) {
                playButton.setText(PLAY);
                errorHandler.accept(error);
                return;
            }

            try {
                createPlayer(path);
                play();

            } catch (RuntimeException exception) {
                playButton.setText(PLAY);
                errorHandler.accept(exception);
            }
        }));
    }

    private void createPlayer(Path file) {

        MediaPlayer mediaPlayer =
                new MediaPlayer(new Media(file.toUri().toString()));

        mediaPlayer.currentTimeProperty().addListener(
                (observable, oldValue, now) -> updateProgress(now)
        );

        mediaPlayer.setOnReady(() -> updateProgress(mediaPlayer.getCurrentTime()));

        mediaPlayer.setOnEndOfMedia(() -> {
            mediaPlayer.stop(); // back to 0:00, ready to be played again
            playButton.setText(PLAY);
            updateProgress(Duration.ZERO);

            if (active == this) {
                active = null;
            }
        });

        mediaPlayer.setOnError(() -> {
            playButton.setText(PLAY);
            errorHandler.accept(mediaPlayer.getError());
        });

        player = mediaPlayer;
        progress.setDisable(false);
    }

    private void play() {

        if (player == null || disposed) return;

        if (active != null && active != this) {
            active.pause();
        }

        active = this;

        player.play();
        playButton.setText(PAUSE);
    }

    public void pause() {

        if (player != null
                && player.getStatus() == MediaPlayer.Status.PLAYING) {

            player.pause();
        }

        playButton.setText(PLAY);
    }

    /** Stops playback and releases the audio file. The view cannot be used afterwards. */
    public void dispose() {

        disposed = true;

        if (active == this) {
            active = null;
        }

        if (player != null) {
            player.stop();
            player.dispose();
            player = null;
        }
    }

    // ------------------------------------------------------------ progress

    private void seekToSlider() {

        if (player == null || disposed) return;

        long total = totalMs();

        if (total > 0) {
            player.seek(Duration.millis(progress.getValue() * total));
        }
    }

    private void updateProgress(Duration now) {

        if (progress.isValueChanging() || now == null) return;

        long total = totalMs();
        double current = now.isUnknown() ? 0 : now.toMillis();

        updatingSlider = true;
        progress.setValue(
                total > 0 ? Math.min(1.0, Math.max(0.0, current / total)) : 0
        );
        updatingSlider = false;

        timeLabel.setText(clock((long) current) + " / " + clock(total));
    }

    private long totalMs() {

        if (player != null) {
            Duration total = player.getTotalDuration();

            if (total != null && !total.isUnknown() && !total.isIndefinite()) {
                return (long) total.toMillis();
            }
        }

        return fallbackDurationMs;
    }

    private static String clock(long millis) {
        long seconds = Math.round(millis / 1000.0);
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }
}