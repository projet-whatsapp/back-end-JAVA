package com.whatsapp.ui;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.scene.Node;
import javafx.util.Duration;

public final class Motion {

    private static final boolean REDUCED_MOTION =
            Boolean.getBoolean("whatsapp.reducedMotion")
                    || Boolean.parseBoolean(System.getenv().getOrDefault("WHATSAPP_REDUCED_MOTION", "false"));

    private Motion() {
    }

    public static boolean isReducedMotion() {
        return REDUCED_MOTION;
    }

    public static void fadeIn(Node node) {
        if (REDUCED_MOTION || node == null) {
            return;
        }
        FadeTransition fade = new FadeTransition(Duration.millis(180), node);
        fade.setFromValue(0.0);
        fade.setToValue(1.0);
        fade.setInterpolator(Interpolator.EASE_OUT);
        fade.play();
    }
}
