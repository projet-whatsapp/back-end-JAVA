package com.whatsapp.ui;

import com.whatsapp.model.Message;
import com.whatsapp.model.MessageStatus;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import org.kordamp.ikonli.javafx.FontIcon;

import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

/** A content-sized row shared by text, voice and attachment cells. */
public final class MessageBubble extends VBox {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy");

    public MessageBubble(ListView<Message> list, int index, Message message, boolean own,
                         Node media, Consumer<Message> delete, boolean group, Runnable download) {
        setAlignment(Pos.CENTER);
        var sent = message.getSentAt();
        var previous = index > 0 && index < list.getItems().size() ? list.getItems().get(index - 1) : null;
        if (sent != null && (previous == null || previous.getSentAt() == null
                || !previous.getSentAt().toLocalDate().equals(sent.toLocalDate()))) {
            Label day = new Label(sent.format(DAY));
            day.getStyleClass().add("date-break");
            getChildren().add(day);
        }
        HBox meta = new HBox(4);
        meta.setAlignment(Pos.CENTER_RIGHT);
        Label time = new Label(sent == null ? "" : sent.format(TIME));
        time.getStyleClass().add("message-author");
        meta.getChildren().add(time);
        if (own && !message.isDeleted() && message.getStatus() != null) {
            var state = message.getStatus();
            Label receipt = new Label(state == MessageStatus.SENT ? "✓" : "✓✓");
            receipt.getStyleClass().add(state == MessageStatus.READ ? "read" : "message-author");
            receipt.setAccessibleText(state.name());
            receipt.setTooltip(new Tooltip(state.name()));
            meta.getChildren().add(receipt);
        }
        boolean photo = message.getAttachment() != null
                && message.getAttachment().getFileType() == com.whatsapp.model.FileType.IMAGE;
        boolean hasText = message.getContent() != null && !message.getContent().isBlank() && !message.isVoice();
        VBox bubble = new VBox(2);
        bubble.setMinWidth(0);
        bubble.getStyleClass().addAll("message-bubble", own ? "own-message" : "received-message");
        if (photo) bubble.getStyleClass().add("photo-bubble");
        bubble.maxWidthProperty().bind(list.widthProperty().multiply(.67));
        boolean continued = previous != null && previous.getSenderId() == message.getSenderId()
                && sent != null && previous.getSentAt() != null && previous.getSentAt().toLocalDate().equals(sent.toLocalDate())
                && previous.getSentAt().plusMinutes(4).isAfter(sent);
        if (group && !own && !continued) {
            Label sender = new Label(message.getSenderName());
            sender.getStyleClass().add("sender-title");
            sender.setMinWidth(0);
            bubble.getChildren().add(sender);
        }
        if (media != null) bubble.getChildren().add(media);
        if (media == null || hasText && (message.getAttachment() == null || !message.getContent().equals(message.getAttachment().getFileName()))) {
            Label text = new Label(message.isDeleted() ?
                    own ? "You deleted this message." : "This message was deleted." : message.getContent());
            if (message.isDeleted()) text.getStyleClass().add("deleted-note");
            text.setWrapText(true);
            text.setMinWidth(0);
            text.getStyleClass().add("bubble-body");
            bubble.getChildren().add(text);
        }
        bubble.getChildren().add(meta);
        HBox row = new HBox(5);
        row.setAlignment(own ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        row.getChildren().add(bubble);
        if (group && !own && !continued) row.getChildren().addFirst(Avatars.workspace(message.getSenderName(), null, "avatar-sm"));

        ContextMenu menu = new ContextMenu();
        HBox actions = new HBox(2);
        actions.getStyleClass().add("message-tools");
        if (hasText) {
            Runnable copy = () -> {
                ClipboardContent data = new ClipboardContent();
                data.putString(message.getContent());
                Clipboard.getSystemClipboard().setContent(data);
            };
            actions.getChildren().add(tool("Copy message", "mdi2c-content-copy", copy));
            menu.getItems().add(item("Copy message", copy));
        }
        if (download != null) menu.getItems().add(item("Download attachment", download));
        if (delete != null) menu.getItems().add(item("Delete message…", () -> delete.accept(message)));
        if (!menu.getItems().isEmpty()) {
            Button more = tool("Message actions", "mdi2d-dots-horizontal", null);
            more.setOnAction(e -> menu.show(more, javafx.geometry.Side.BOTTOM, 0, 2));
            actions.getChildren().add(more);
            actions.opacityProperty().bind(javafx.beans.binding.Bindings.when(row.hoverProperty()
                    .or(more.focusedProperty()).or(menu.showingProperty())
                    .or(actions.getChildren().getFirst().focusedProperty())).then(1.0).otherwise(0.0));
            row.setOnContextMenuRequested(e -> {
                menu.show(row, e.getScreenX(), e.getScreenY());
                e.consume();
            });
            row.getChildren().add(own ? 0 : row.getChildren().size(), actions);
        }
        getChildren().add(row);
    }

    private static MenuItem item(String label, Runnable action) {
        MenuItem item = new MenuItem(label);
        item.setOnAction(e -> action.run());
        return item;
    }

    private static Button tool(String label, String icon, Runnable action) {
        Button b = new Button("", new FontIcon(icon));
        b.getStyleClass().add("media-action");
        b.setAccessibleText(label);
        b.setTooltip(new Tooltip(label));
        if (action != null) b.setOnAction(e -> action.run());
        return b;
    }
}
