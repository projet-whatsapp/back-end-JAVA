package com.whatsapp.controller;

import com.whatsapp.model.*;
import com.whatsapp.ui.*;
import com.whatsapp.protocol.Protocol.Envelope;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import org.kordamp.ikonli.javafx.FontIcon;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class GroupsController implements AutoCloseable {
    @FXML private VBox directory, state, choices;
    @FXML private StackPane overlay;
    @FXML private ScrollPane scroll;
    @FXML private FlowPane cards;
    @FXML private HBox previews;
    @FXML private TextField search, name, description, lookup;
    @FXML private Label heading, count, status, selection, error;
    @FXML private Button retry, create, save, cancel, picture, leave;

    private final ChatSession session = ChatSession.getInstance();
    private final com.whatsapp.client.ChatClient client = session.getClient();
    private final Map<Long, User> people = new LinkedHashMap<>();
    private final Set<Long> selected = new LinkedHashSet<>();
    private List<Conversation> groups = List.of();
    private Conversation editing;
    private String image;
    private long request, editorVersion;
    private boolean editable;
    private Consumer<Long> open;
    private java.util.function.BiConsumer<Conversation, String> groupCall;
    void setGroupCall(java.util.function.BiConsumer<Conversation, String> action) { groupCall = action; }
    private final Consumer<Envelope> events = event -> {
        if ("GROUP_CHANGED".equals(event.type()) || "MESSAGE_RECEIVED".equals(event.type()))
            Platform.runLater(() -> { if (directory.getScene() != null) refresh(); });
    };
    private final javafx.beans.value.ChangeListener<User> account = (o, old, user) -> {
        closeEditor();
        groups = List.of();
        search.clear();
        refresh();
    };

    @FXML private void initialize() {
        search.textProperty().addListener(o -> render());
        lookup.textProperty().addListener(o -> renderChoices());
        name.textProperty().addListener(o -> updatePhoto());
        scroll.viewportBoundsProperty().addListener(o -> sizeCards());
        directory.sceneProperty().addListener((o, old, scene) -> { if (scene != null) refresh(); });
        overlay.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ESCAPE && !cancel.isDisabled()) closeEditor();
        });
        client.addEventListener(events);
        session.currentUserProperty().addListener(account);
        refresh();
    }

    void onOpen(Consumer<Long> handler) { open = handler; }

    private static void show(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private void state(String message, boolean retryable) {
        show(state, true);
        show(scroll, false);
        show(retry, retryable);
        status.setText(message);
        count.setText("YOUR GROUPS");
    }

    @FXML private void refresh() {
        long version = ++request;
        boolean ready = session.getCurrentUser() != null && client.isConnected();
        create.setDisable(!ready || !client.signedInAs(session.getCurrentUser().getId()));
        create.setTooltip(create.isDisabled() ? new Tooltip("Sign in to create a group") : null);
        search.setDisable(!ready);
        if (!ready) {
            cards.getChildren().clear();
            state("Sign in to view your groups", false);
            return;
        }
        if (groups.isEmpty()) state("Loading groups…", false);
        client.listConversations().whenComplete((list, failure) -> Platform.runLater(() -> {
            if (version != request) return;
            if (failure != null) { state(reason(failure), true); return; }
            groups = list.stream().filter(Conversation::isGroup).toList();
            render();
        }));
    }

    private static String reason(Throwable e) {
        while (e.getCause() != null) e = e.getCause();
        return Objects.toString(e.getMessage(), "Unable to load groups.");
    }

    private void render() {
        String q = search.getText().strip().toLowerCase(Locale.ROOT);
        cards.getChildren().clear();
        for (var group : groups) {
            if ((group.getTitle() + " " + Objects.toString(group.getDescription(), "")).toLowerCase(Locale.ROOT).contains(q))
                cards.getChildren().add(card(group));
        }
        if (cards.getChildren().isEmpty()) {
            state(q.isBlank() ? "Create a group to start chatting together" : "No matching groups", false);
            return;
        }
        show(state, false);
        show(scroll, true);
        count.setText("YOUR GROUPS   ·   " + cards.getChildren().size());
        sizeCards();
    }

    private void sizeCards() {
        double width = Math.max(280, scroll.getViewportBounds().getWidth() - 24);
        int cols = Math.max(1, (int) ((width + 16) / 340));
        for (Node card : cards.getChildren()) ((VBox)card).setPrefWidth(Math.floor((width+16)/cols)-16);
    }

    private VBox card(Conversation chat) {
        Label title = new Label(chat.getTitle());
        title.setTooltip(new Tooltip(chat.getTitle()));
        title.getStyleClass().add("section-title");
        title.setMinWidth(0);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        MenuButton more = new MenuButton("", new FontIcon("mdi2d-dots-horizontal"));
        more.getStyleClass().add("bubble-menu");
        more.setAccessibleText("Group options");
        more.setTooltip(new Tooltip("Group options"));
        HBox top = new HBox(10, Avatars.workspace(chat.getTitle(), chat.getAvatar(), "avatar-md"), title, more);
        top.setAlignment(Pos.CENTER_LEFT);
        Label about = new Label(Objects.toString(chat.getDescription(), "").isBlank() ?
                "No group description" : chat.getDescription());
        about.setWrapText(true);
        about.setPrefHeight(40);
        about.setMinWidth(0);
        about.getStyleClass().add("group-note");
        HBox avatars = new HBox(-4);
        chat.getParticipants().stream().limit(4).forEach(u ->
                avatars.getChildren().add(Avatars.workspace(u.getFullName(), u.getProfilePicture(), "avatar-sm")));
        HBox roster = new HBox(12, avatars, new Label(chat.getParticipants().size() + (chat.getParticipants().size() == 1 ? " member" : " members")));
        roster.setAlignment(Pos.CENTER_LEFT);
        Label last = new Label(chat.getUpdatedAt() == null ? "" :
                chat.getUpdatedAt().format(java.time.format.DateTimeFormatter.ofPattern("d MMM · HH:mm")));
        last.getStyleClass().add("group-note");
        last.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(last, Priority.ALWAYS);
        Button button = new Button("Open chat");
        button.getStyleClass().add("button-secondary");
        button.setOnAction(e -> open.accept(chat.getId()));
        HBox bottom = new HBox(5, last, button);
        bottom.setAlignment(Pos.CENTER_LEFT);
        if (groupCall != null && chat.getParticipants().size() > 1) for (String type : List.of("AUDIO","VIDEO")) {
            Button b = new Button("", new FontIcon(type.equals("AUDIO") ? "mdi2p-phone-outline" : "mdi2v-video-outline"));
            b.getStyleClass().add("icon-button");
            b.setAccessibleText(type.equals("AUDIO") ? "Audio call a member" : "Video call a member");
            b.setTooltip(new Tooltip(b.getAccessibleText()));
            b.setOnAction(e -> groupCall.accept(chat, type));
            bottom.getChildren().add(bottom.getChildren().size()-1, b);
        }
        VBox card = new VBox(12, top, about, roster, new Separator(), bottom);
        card.getStyleClass().add("group-card");
        ContextMenu menu = new ContextMenu();
        for (var items : List.of(menu.getItems(), more.getItems())) {
            MenuItem view = new MenuItem("Open chat");
            view.setOnAction(e -> button.fire());
            items.add(view);
            if (chat.getAdminId() != null && client.signedInAs(session.getCurrentUser().getId())) {
                MenuItem manage = new MenuItem("Members & group settings");
                manage.setOnAction(e -> edit(chat));
                items.add(manage);
            }
        }
        card.setOnContextMenuRequested(e -> menu.show(card, e.getScreenX(), e.getScreenY()));
        return card;
    }

    @FXML private void createGroup() { edit(null); }

    void edit(Conversation chat) {
        User me = session.getCurrentUser();
        if (me == null) return;
        long version = ++editorVersion;
        editing = chat;
        editable = chat == null || Objects.equals(chat.getAdminId(), me.getId());
        image = chat == null ? null : chat.getAvatar();
        heading.setText(chat == null ? "Create group" : editable ? "Manage group" : "Group members");
        name.setText(chat == null ? "" : chat.getTitle());
        description.setText(chat == null ? "" : chat.getDescription());
        name.setEditable(editable);
        description.setEditable(editable);
        picture.setDisable(!editable);
        updatePhoto();
        people.clear();
        selected.clear();
        if (chat != null) for (User u : chat.getParticipants()) {
            people.put(u.getId(), u);
            selected.add(u.getId());
        }
        people.put(me.getId(), me);
        selected.add(me.getId());
        lookup.clear();
        lookup.setPromptText(editable ? "Find a contact…" : "Find a member…");
        error.setText("");
        save.setText(chat == null ? "Create" : "Save changes");
        show(save, editable);
        show(leave, chat != null);
        cancel.setText(editable ? "Cancel" : "Close");
        directory.setDisable(true);
        show(overlay, true);
        Motion.fadeIn(overlay);
        renderChoices();
        name.requestFocus();
        if (editable) {
            save.setDisable(true);
            client.listContacts().whenComplete((list, failure) -> Platform.runLater(() -> {
                if (version != editorVersion) return;
                if (failure != null) { error.setText(reason(failure)); return; }
                list.forEach(u -> people.put(u.getId(), u));
                if (list.isEmpty() && chat == null) error.setText("Add a contact from Chats first.");
                save.setDisable(false);
                renderChoices();
            }));
        }
    }

    private void renderChoices() {
        choices.getChildren().clear();
        String q = lookup.getText().strip().toLowerCase(Locale.ROOT);
        for (User u : people.values()) {
            if (!(u.getFullName()+" @"+u.getUsername()).toLowerCase(Locale.ROOT).contains(q)) continue;
            boolean admin = editing == null ? u == session.getCurrentUser() : Objects.equals(editing.getAdminId(), u.getId());
            CheckBox check = new CheckBox(u.getFullName() + "  @" + u.getUsername() + (admin ? "  ·  Admin" : ""));
            check.setGraphic(Avatars.workspace(u.getFullName(), u.getProfilePicture(), "avatar-sm"));
            check.setSelected(selected.contains(u.getId()));
            check.setDisable(admin || !editable);
            check.setOnAction(e -> {
                if (check.isSelected()) selected.add(u.getId()); else selected.remove(u.getId());
                updateSelection();
            });
            choices.getChildren().add(check);
        }
        if (choices.getChildren().isEmpty()) choices.getChildren().add(new Label("No matches"));
        updateSelection();
    }

    private void updateSelection() {
        selection.setText("Participants  ·  " + selected.size());
        previews.getChildren().clear();
        selected.stream().limit(10).map(people::get).forEach(u ->
                previews.getChildren().add(Avatars.workspace(u.getFullName(), u.getProfilePicture(), "avatar-sm")));
    }

    private void updatePhoto() {
        picture.setGraphic(Avatars.workspace(name.getText().isBlank() ? "Group" : name.getText(), image, "avatar-md"));
    }

    @FXML private void chooseImage() {
        FileChooser chooser = new FileChooser();
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Photo", "*.png","*.jpg","*.jpeg"));
        var file = chooser.showOpenDialog(overlay.getScene().getWindow());
        if (file == null) return;
        try {
            var source = new javafx.scene.image.Image(file.toURI().toString(), 112, 112, true, true);
            if (source.isError()) throw new java.io.IOException();
            int side = (int)Math.min(source.getWidth(), source.getHeight());
            var square = new java.awt.image.BufferedImage(side, side, java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y=0; y<side; y++) for (int x=0; x<side; x++)
                square.setRGB(x,y,source.getPixelReader().getArgb(x+((int)source.getWidth()-side)/2, y+((int)source.getHeight()-side)/2));
            var out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(square, "jpg", out);
            image = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
            updatePhoto();
        } catch (java.io.IOException e) { error.setText("Choose a readable JPEG or PNG."); }
    }

    @FXML private void saveGroup() {
        if (name.getText().isBlank() || name.getText().length()>80 || description.getText().length()>500) {
            error.setText("Enter a name up to 80 characters and a description up to 500.");
            return;
        }
        if (selected.size()<2) { error.setText("Choose at least one other participant."); return; }
        var original = editing == null ? Set.<Long>of() :
                editing.getParticipants().stream().map(User::getId).collect(Collectors.toSet());
        submit(client.saveGroup(new GroupEdit(editing == null ? 0 : editing.getId(), name.getText(),
                description.getText(), image, Set.copyOf(selected), original)), editing == null);
    }

    @FXML private void leaveGroup() {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, editable ?
                "Leave this group? A remaining member will become the administrator." : "Leave this group?",
                ButtonType.CANCEL, ButtonType.OK);
        confirm.initOwner(overlay.getScene().getWindow());
        if (confirm.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK && editing != null)
            submit(client.leaveGroup(editing.getId()), false);
    }

    private void submit(CompletableFuture<Long> result, boolean enter) {
        long version = editorVersion;
        overlay.setDisable(true);
        result.whenComplete((id, failure) -> Platform.runLater(() -> {
            if (version != editorVersion) return;
            overlay.setDisable(false);
            if (failure != null) { error.setText(reason(failure)); return; }
            closeEditor();
            refresh();
            if (enter) open.accept(id);
        }));
    }

    @FXML private void closeEditor() {
        editorVersion++;
        overlay.setDisable(false);
        show(overlay, false);
        directory.setDisable(false);
        editing = null;
        people.clear();
        selected.clear();
    }

    @Override public void close() {
        request++;
        editorVersion++;
        client.removeEventListener(events);
        session.currentUserProperty().removeListener(account);
    }
}
