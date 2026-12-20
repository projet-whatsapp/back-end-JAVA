package com.whatsapp.ui;

import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;

public final class Avatars {

    private Avatars() {
    }

    public static String initialsOf(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            return "?";
        }
        String[] parts = displayName.trim().split("\\s+");
        if (parts.length == 1) {
            String name = parts[0];
            return name.substring(0, Math.min(2, name.length())).toUpperCase();
        }
        return (parts[0].substring(0, 1) + parts[parts.length - 1].substring(0, 1)).toUpperCase();
    }

    public static StackPane create(String displayName, String sizeStyleClass) {
        StackPane avatar = new StackPane();
        avatar.getStyleClass().addAll("avatar", sizeStyleClass);
        avatar.setAccessibleText(displayName == null ? "Avatar" : displayName + " avatar");
        Label initials = new Label(initialsOf(displayName));
        initials.getStyleClass().add("avatar-initials");
        avatar.getChildren().add(initials);
        return avatar;
    }
}
