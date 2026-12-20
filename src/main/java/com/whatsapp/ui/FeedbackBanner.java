package com.whatsapp.ui;

import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import org.kordamp.ikonli.javafx.FontIcon;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class FeedbackBanner {

    public enum Type {
        INFO("info", "mdi2i-information-outline"),
        SUCCESS("success", "mdi2c-check-circle-outline"),
        ERROR("error", "mdi2a-alert-circle-outline");

        private final String styleClass;
        private final String iconLiteral;

        Type(String styleClass, String iconLiteral) {
            this.styleClass = styleClass;
            this.iconLiteral = iconLiteral;
        }
    }

    private FeedbackBanner() {
    }

    public static void show(HBox banner, FontIcon icon, Label label,
                            Type type, String message, String... extraStyleClasses) {
        List<String> classes = new ArrayList<>(List.of("feedback-banner", type.styleClass));
        classes.addAll(Arrays.asList(extraStyleClasses));
        banner.getStyleClass().setAll(classes);
        if (icon != null) {
            icon.setIconLiteral(type.iconLiteral);
        }
        label.setText(message);
        banner.setVisible(true);
        banner.setManaged(true);
        Motion.fadeIn(banner);
    }

    public static void hide(HBox banner) {
        banner.setVisible(false);
        banner.setManaged(false);
    }
}
