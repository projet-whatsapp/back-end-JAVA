package com.whatsapp.ui;

import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;

public final class Avatars {

    /** Only the workspace uses these hues. Keep authentication avatars unchanged. */
    public static StackPane workspace(String name, String picture, String size) {
        StackPane avatar = create(name, size);
        int hue = Math.floorMod(java.util.Objects.hashCode(name), 6);
        avatar.getStyleClass().add("pastel-" + hue);
        // Only decode embedded pictures. A peer-supplied path must never open local files.
        if (picture != null && picture.startsWith("data:image/") && picture.contains(";base64,")) {
            try {
                byte[] bytes = java.util.Base64.getDecoder().decode(picture.substring(picture.indexOf(',') + 1));
                var image = new javafx.scene.image.Image(new java.io.ByteArrayInputStream(bytes), 160, 160, true, true);
                if (!image.isError()) {
                    double side = Math.min(image.getWidth(), image.getHeight());
                    var view = new javafx.scene.image.ImageView(image);
                    view.setViewport(new javafx.geometry.Rectangle2D((image.getWidth()-side)/2, (image.getHeight()-side)/2, side, side));
                    double d = size.equals("avatar-lg") ? 70 : size.equals("avatar-md") ? 40 : 26;
                    view.setFitWidth(d);
                    view.setFitHeight(d);
                    view.setClip(new javafx.scene.shape.Circle(d/2, d/2, d/2));
                    avatar.getChildren().setAll(view);
                }
            } catch (IllegalArgumentException ignored) { /* Unsupported data falls back to initials. */ }
        }
        return avatar;
    }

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
