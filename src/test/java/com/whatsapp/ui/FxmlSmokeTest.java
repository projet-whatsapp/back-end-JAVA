package com.whatsapp.ui;

import com.whatsapp.controller.MainViewController;
import com.whatsapp.controller.MessagesController;
import com.whatsapp.controller.ProfileController;
import com.whatsapp.model.User;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Native JavaFX checks, enabled explicitly on a machine with a working display. */
@EnabledIfEnvironmentVariable(named = "WHATSAPP_TEST_UI", matches = "true")
class FxmlSmokeTest {
    private static String previousHost;
    private static String previousPort;

    @BeforeAll
    static void startJavaFxOnce() throws Exception {
        previousHost = System.getProperty("chat.server.host");
        previousPort = System.getProperty("chat.server.port");
        System.setProperty("chat.server.host", "127.0.0.1");
        // A closed ephemeral port makes connection attempts fail without contacting a running app server.
        try (ServerSocket unusedPort = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            System.setProperty("chat.server.port", Integer.toString(unusedPort.getLocalPort()));
        }
        CountDownLatch ready = new CountDownLatch(1);
        Runnable startup = () -> {
            Platform.setImplicitExit(false);
            ready.countDown();
        };
        try {
            Platform.startup(startup);
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(startup);
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS), "JavaFX must initialize within ten seconds");
    }

    @AfterAll
    static void cleanUpSession() throws Exception {
        onFx(() -> {
            ChatSession.getInstance().setCurrentUser(null);
            ChatSession.getInstance().close();
            return null;
        });
        restoreProperty("chat.server.host", previousHost);
        restoreProperty("chat.server.port", previousPort);
        // The toolkit is shared for the test JVM; do not call Platform.exit() between tests.
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "layout/main-view.fxml",
            "screens/login-view.fxml",
            "screens/signup-view.fxml",
            "screens/messages-view.fxml",
            "screens/profile-view.fxml",
            "screens/welcome-view.fxml",
            "screens/groups-view.fxml",
            "screens/calls-view.fxml"
    })
    void screensLoadWithTheirControlsAndStylesWithoutOpeningAWindow(String resource) throws Exception {
        onFx(() -> {
            URL location = getClass().getResource("/com/whatsapp/view/" + resource);
            assertNotNull(location, resource);
            FXMLLoader loader = new FXMLLoader(location);
            Parent root = loader.load();
            assertNotNull(root);
            Scene scene = new Scene(root, 1100, 720);
            root.applyCss();
            root.layout();
            assertNull(scene.getWindow(), "This smoke test must never open a visible window");
            Object controller = loader.getController();
            if (resource.equals("layout/main-view.fxml")) {
                assertInstanceOf(MainViewController.class, controller);
                assertInstanceOf(AutoCloseable.class, controller);
            }
            if (resource.equals("screens/messages-view.fxml")) {
                assertInstanceOf(MessagesController.class, controller);
                assertNotNull(loader.getNamespace().get("messageInput"));
                assertNotNull(loader.getNamespace().get("userSelector"));
            } else if (resource.equals("screens/profile-view.fxml")) {
                assertInstanceOf(ProfileController.class, controller);
            }
            String screenName = Path.of(resource).getFileName().toString().replace(".fxml", "");
            saveSnapshot(root, screenName + "-1100x720.png");
            scene.getWindow();
            root.resize(850, 550);
            root.applyCss();
            root.layout();
            saveSnapshot(root, screenName + "-850x550.png");
            if (controller instanceof AutoCloseable closeable) {
                closeable.close();
                closeable.close(); // Cleanup should also be safe when app shutdown follows navigation cleanup.
            }
            return null;
        });
    }

    @Test
    void sidebarOpensSettingsAndSwitchesScreensOffline() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/layout/main-view.fxml"));
            Parent shell = loader.load();
            new Scene(shell, 1024, 768);
            try (MainViewController controller = loader.getController()) {
                shell.applyCss();
                shell.layout();
                ((Button) shell.lookup("#devModeButton")).fire();
                ((Button) shell.lookup("#settingsButton")).fire();
                shell.applyCss();
                shell.layout();
                assertTrue(shell.lookup("#settingsBox").isVisible());
                ((Button) shell.lookup("#devToolsToggle")).fire();
                shell.lookup("#shade").setOpacity(1);
                shell.lookup(".chat-screen").setOpacity(1);
                shell.applyCss();
                shell.layout();
                saveSnapshot(shell, "settings-1024x768.png");
                ((Button) shell.lookup("#closeSheet")).fire();
                ((Button) shell.lookup("#callsButton")).fire();
                assertNotNull(shell.lookup("#historyFilter"));
                ((Button) shell.lookup("#messagesButton")).fire();
                assertNotNull(shell.lookup("#messageInput"));
            }
            return null;
        });
    }

    @Test
    void profileFeedbackBannerBecomesVisibleWithSemanticErrorClass() throws Exception {
        onFx(() -> {
            ChatSession session = ChatSession.getInstance();
            User user = new User("smoke_profile", "Smoke Profile", "+212600000001", "password123");
            user.setId(42);
            session.setCurrentUser(user);

            FXMLLoader loader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/screens/profile-view.fxml"));
            Parent root = loader.load();
            Scene scene = new Scene(root, 850, 550);
            root.applyCss();
            root.layout();

            ProfileController controller = loader.getController();
            var namespace = loader.getNamespace();
            javafx.scene.layout.HBox statusBox = (javafx.scene.layout.HBox) namespace.get("statusBox");
            Label statusLabel = (Label) namespace.get("statusLabel");
            Label phoneError = (Label) namespace.get("phoneError");
            TextField phoneField = (TextField) namespace.get("phoneNumberField");
            Button saveButton = (Button) namespace.get("saveButton");

            assertFalse(statusBox.isVisible(), "Status banner starts hidden");

            phoneField.setText("123");
            saveButton.fire();

            assertTrue(statusBox.isVisible() && statusBox.isManaged(), "Save validation feedback must be visible");
            assertTrue(statusBox.getStyleClass().contains("error"), "Invalid phone must use the error banner style");
            assertTrue(phoneError.isVisible(), "Phone field must show an inline error");
            assertTrue(phoneField.getStyleClass().contains("error"));
            assertFalse(statusLabel.getText().isBlank());
            saveSnapshot(root, "profile-validation-error-850x550.png");

            phoneField.setText("+212600000002");
            assertFalse(phoneError.isVisible(), "Typing clears the stale inline phone error");
            assertFalse(phoneField.getStyleClass().contains("error"));

            session.setCurrentUser(null);
            controller.close();
            return null;
        });
    }

    @Test
    void messagesDevToolsAreCollapsibleAndVoiceIsHonestlyDisabled() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/screens/messages-view.fxml"));
            loader.load();
            MessagesController controller = loader.getController();
            var namespace = loader.getNamespace();

            javafx.scene.layout.VBox devPanel = (javafx.scene.layout.VBox) namespace.get("devToolsPanel");
            Button devToggle = (Button) namespace.get("devToolsToggle");
            Button voiceButton = (Button) namespace.get("voiceButton");

            assertFalse(devPanel.isVisible(), "Developer tools start collapsed");
            devToggle.fire();
            assertTrue(devPanel.isVisible() && devPanel.isManaged(), "Developer tools expand on demand");
            devToggle.fire();
            assertFalse(devPanel.isVisible(), "Developer tools collapse again");

            assertTrue(voiceButton.isDisabled(), "Voice messaging must not look like an active sender");

            controller.close();
            return null;
        });
    }

    @Test
    void rendersSignedInChatShellForVisualReview() throws Exception {
        onFx(() -> {
            ChatSession session = ChatSession.getInstance();
            User me = new User("ferdaous", "Ferdaous El Amrani", "+212600000001", "password123");
            me.setId(1);
            session.setCurrentUser(me);

            FXMLLoader sidebarLoader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/components/sidebar.fxml"));
            Parent sidebar = sidebarLoader.load();
            ((com.whatsapp.controller.SidebarController) sidebarLoader.getController()).selectSection("messages");
            FXMLLoader messagesLoader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/screens/messages-view.fxml"));
            Parent messages = messagesLoader.load();

            @SuppressWarnings("unchecked")
            javafx.scene.control.ListView<com.whatsapp.model.Conversation> conversations =
                    (javafx.scene.control.ListView<com.whatsapp.model.Conversation>) messagesLoader.getNamespace().get("conversationList");
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            conversations.getItems().setAll(
                    conversation(1, "Amina Benali", now.minusMinutes(4)),
                    conversation(2, "Youssef Alami", now.minusHours(2)),
                    conversation(3, "Salma Idrissi", now.minusDays(1))
            );
            conversations.getSelectionModel().select(0);

            @SuppressWarnings("unchecked")
            javafx.scene.control.ListView<com.whatsapp.model.Message> messageList =
                    (javafx.scene.control.ListView<com.whatsapp.model.Message>) messagesLoader.getNamespace().get("messageList");
            messageList.getItems().setAll(
                    message(1, 2, "Amina Benali", "Salam Ferdaous! Are we still meeting at 4 PM?", now.minusMinutes(12), null),
                    message(2, 1, "Ferdaous El Amrani", "Yes! I'll send you the project notes right after.", now.minusMinutes(10), com.whatsapp.model.MessageStatus.READ),
                    message(3, 2, "Amina Benali", "Perfect, thank you.", now.minusMinutes(4), null)
            );
            ((Label) messagesLoader.getNamespace().get("conversationTitle")).setText("Amina Benali");
            ((Label) messagesLoader.getNamespace().get("connectionLabel")).setText("Online");
            ((javafx.scene.layout.Region) messagesLoader.getNamespace().get("statusDot"))
                    .getStyleClass().setAll("status-dot", "connected");

            javafx.scene.layout.BorderPane shell = new javafx.scene.layout.BorderPane();
            shell.getStyleClass().add("app-root");
            shell.setLeft(sidebar);
            shell.setCenter(messages);
            Scene scene = new Scene(shell, 1100, 720);
            scene.getStylesheets().addAll(messages.getStylesheets());
            shell.applyCss();
            shell.layout();
            saveSnapshot(shell, "chat-shell-1100x720.png");

            shell.resize(850, 550);
            shell.applyCss();
            shell.layout();
            saveSnapshot(shell, "chat-shell-850x550.png");

            var controls = messagesLoader.getNamespace();
            Button info = (Button) controls.get("info");
            var details = (javafx.scene.layout.VBox) controls.get("details");
            assertFalse(details.isVisible());
            assertFalse(((javafx.scene.Node)controls.get("findBar")).isManaged());
            shell.resize(1366, 768);
            shell.applyCss();
            shell.layout();
            assertTrue(details.isVisible());
            shell.resize(850, 550);
            shell.layout();
            assertFalse(details.isVisible());
            info.fire();
            assertTrue(details.isVisible());
            details.setOpacity(1);
            for (int[] size : new int[][]{{850,550}, {1024,768}, {1280,720}, {1366,768}, {1440,900}, {1920,1080}}) {
                shell.resize(size[0], size[1]);
                shell.applyCss();
                shell.layout();
                assertEquals(size[0] >= 1126, conversations.isVisible() && conversations.getParent().isVisible());
                assertTrue(messageList.getWidth() > 400);
                assertTrue(((javafx.scene.control.TextArea) controls.get("messageInput")).getWidth() > 140);
                if (size[0] == 1366) saveSnapshot(shell, "details-1366x768.png");
            }
            info.fire();
            assertFalse(details.isVisible());
            ((Button) controls.get("find")).fire();
            ((TextField) controls.get("query")).setText("perfect");
            ((TextField) controls.get("query")).fireEvent(new javafx.event.ActionEvent());
            assertEquals(2, messageList.getSelectionModel().getSelectedIndex());
            ((Button) controls.get("newChat")).fire();
            assertTrue(((javafx.scene.Node) controls.get("contactBox")).isVisible());
            var shade = (javafx.scene.layout.StackPane) controls.get("shade");
            shade.setOpacity(1);
            shell.resize(850, 550);
            shell.applyCss();
            shell.layout();
            saveSnapshot(shell, "new-chat-850x550.png");
            ((Button) controls.get("closeSheet")).fire();
            assertFalse(((javafx.scene.Node) controls.get("shade")).isVisible());

            ((javafx.scene.control.CheckBox) controls.get("dark")).fire();
            assertTrue(shell.getStyleClass().contains("dark"));
            messageList.getItems().add(message(4, 2, "Amina Benali", "https://example.org/" + "x".repeat(200),
                    now, null));
            shell.applyCss();
            shell.layout();
            for (var bubble : messageList.lookupAll(".message-bubble")) {
                assertTrue(bubble.getLayoutBounds().getWidth() <= messageList.getWidth() * .7);
            }
            saveSnapshot(shell, "dark-chat-850x550.png");
            var voice = message(5, 2, "Amina Benali", null, now, null);
            voice.setMessageType("VOICE");
            voice.setAttachmentId(100L);
            voice.setDurationMs(3500L);
            var second = message(6, 1, "Ferdaous", null, now, com.whatsapp.model.MessageStatus.READ);
            second.setMessageType("VOICE");
            second.setAttachmentId(101L);
            second.setDurationMs(120000L);
            ((javafx.scene.control.CheckBox) controls.get("dark")).fire();
            var group = conversations.getItems().get(1);
            group.setTitle("Design studio");
            group.setGroup(true);
            group.setParticipants(java.util.List.of(me, new User("amina", "Amina Benali", "", null)));
            group.setAdminId(1L);
            group.setDescription("Project notes and feedback");
            conversations.getSelectionModel().select(group);
            assertFalse(details.isVisible());
            info.fire();
            messageList.getItems().setAll(voice, second);
            for (int width : new int[]{850, 1150, 1440, 1920, 1366}) {
                shell.resize(width, 768);
                shell.applyCss();
                shell.layout();
                int visible = 0;
                for (var slider : messageList.lookupAll(".voice-slider")) {
                    if (slider.getLayoutBounds().getWidth() <= 0) continue;
                    visible++;
                    var track = slider.lookup(".track");
                    var bounds = slider.localToScene(slider.getLayoutBounds());
                    var actual = track.localToScene(track.getLayoutBounds());
                    assertTrue(actual.getMinX() >= bounds.getMinX() && actual.getMaxX() <= bounds.getMaxX(),
                            "SliderSkin must keep the track inside the slider at width " + width);
                }
                assertEquals(2, visible);
            }
            saveSnapshot(shell, "group-voice.png");
            shell.applyCss();
            shell.layout();
            assertNotNull(messageList.lookup(".voice-slider"));
            assertTrue(messageList.lookup(".voice-player").getLayoutBounds().getWidth() < messageList.getWidth() * .7);
            conversations.getSelectionModel().selectFirst();
            assertEquals("Contact info", ((Label) controls.get("detailsTitle")).getText());
            assertTrue(details.isVisible());
            assertTrue(messageList.getItems().isEmpty(), "Changing chats clears group media");
            session.setCurrentUser(null);
            assertTrue(messageList.getItems().isEmpty());
            ((AutoCloseable) sidebarLoader.getController()).close();
            ((AutoCloseable) messagesLoader.getController()).close();
            return null;
        });
    }

    @Test
    void imagePreviewResizesAndRedactionRemovesIt() throws Exception {
        var fixture = Path.of("target", "ui-previews", "test-photo.png");
        Files.createDirectories(fixture.getParent());
        var pixels = new BufferedImage(640, 320, BufferedImage.TYPE_INT_RGB);
        var paint = pixels.createGraphics();
        paint.setPaint(new java.awt.GradientPaint(0, 0, new java.awt.Color(0x305BB2), 640, 320, new java.awt.Color(0x81D9C8)));
        paint.fillRect(0,0,640,320);
        paint.dispose();
        ImageIO.write(pixels, "png", fixture.toFile());
        var loader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/screens/messages-view.fxml"));
        var photo = message(80, 2, "Amina Benali", "A color study", java.time.LocalDateTime.now(), null);
        var file = new com.whatsapp.model.Attachment();
        file.setFileType(com.whatsapp.model.FileType.IMAGE);
        file.setStoredName("abc.png");
        file.setFileName("sample.png");
        photo.setAttachment(file);
        Parent root = onFx(() -> {
            Parent parent = loader.load();
            new Scene(parent, 920, 610);
            return parent;
        });
        onFx(() -> {
            var ctl = loader.getController();
            var cache = ctl.getClass().getDeclaredField("mediaPreviewCache");
            cache.setAccessible(true);
            @SuppressWarnings("unchecked")
            var files = (java.util.Map<String,java.util.concurrent.CompletableFuture<java.io.File>>)cache.get(ctl);
            files.put("abc.png", java.util.concurrent.CompletableFuture.completedFuture(fixture.toFile()));
            @SuppressWarnings("unchecked")
            var messages = (javafx.scene.control.ListView<com.whatsapp.model.Message>) loader.getNamespace().get("messageList");
            messages.getItems().setAll(photo);
            root.applyCss();
            root.layout();
            return null;
        });
        try {
            var loaded = new java.util.concurrent.CompletableFuture<Void>();
            onFx(() -> {
                var view = (javafx.scene.image.ImageView)root.lookup(".media-image");
                assertNotNull(view);
                var image = view.getImage();
                if (image.getProgress() == 1) loaded.complete(null);
                else image.progressProperty().addListener(o -> { if (image.getProgress() == 1) loaded.complete(null); });
                return null;
            });
            loaded.get(5, TimeUnit.SECONDS);
            onFx(() -> {
                for (int width : new int[]{850, 1300, 920}) {
                    root.resize(width, 610);
                    root.applyCss();
                    root.layout();
                    var image = root.lookup(".media-image");
                    var bubble = root.lookup(".photo-bubble");
                    var bounds = image.localToScene(image.getLayoutBounds());
                    assertEquals(2, bounds.getWidth()/bounds.getHeight(), .01);
                    assertTrue(bubble.localToScene(bubble.getLayoutBounds()).contains(bounds));
                }
                photo.redact();
                ((javafx.scene.control.ListView<?>)loader.getNamespace().get("messageList")).refresh();
                root.applyCss();
                root.layout();
                assertNull(root.lookup(".media-image"));
                assertNotNull(root.lookup(".deleted-note"));
                return null;
            });
        } finally {
            onFx(() -> { ((AutoCloseable)loader.getController()).close(); return null; });
        }
    }

    @Test
    void groupDirectoryAndMeetingLayout() throws Exception {
        onFx(() -> {
            User me = new User("ferdaous", "Ferdaous El Amrani", "", null);
            me.setId(1);
            User peer = new User("amina", "Amina Benali", "", null);
            peer.setId(2);
            ChatSession.getInstance().setCurrentUser(me);
            var now = java.time.LocalDateTime.now();
            var groups = java.util.List.of(conversation(18, "Design studio", now), conversation(19, "Study group", now.minusHours(2)));
            for (var chat : groups) {
                chat.setGroup(true);
                chat.setAdminId(1L);
                chat.setParticipants(java.util.List.of(me, peer));
                chat.setDescription(chat.getId()==18 ? "Project notes and feedback" : "Weekly revision sessions");
            }
            var loader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/screens/groups-view.fxml"));
            Parent root = loader.load();
            var controller = loader.getController();
            new Scene(root, 1040, 700);
            var data = controller.getClass().getDeclaredField("groups");
            data.setAccessible(true);
            data.set(controller, groups);
            var search = (TextField) loader.getNamespace().get("search");
            search.setDisable(false);
            var callsHook = controller.getClass().getDeclaredField("groupCall");
            callsHook.setAccessible(true);
            callsHook.set(controller, (java.util.function.BiConsumer<com.whatsapp.model.Conversation, String>)(chat, type) -> fail("Unexpected call"));
            search.setText("study");
            root.applyCss();
            root.layout();
            assertEquals(1, root.lookupAll(".group-card").size());
            search.clear();
            root.applyCss();
            root.layout();
            assertEquals(2, root.lookupAll(".group-card").size());
            saveSnapshot(root, "group-directory.png");
            var edit = controller.getClass().getDeclaredMethod("edit", com.whatsapp.model.Conversation.class);
            edit.setAccessible(true);
            edit.invoke(controller, groups.getFirst());
            root.resize(850, 550);
            root.applyCss();
            root.layout();
            root.lookup("#overlay").setOpacity(1);
            saveSnapshot(root, "group-editor.png");
            ((Button)root.lookup("#cancel")).fire();
            assertFalse(root.lookup("#overlay").isManaged());
            ((AutoCloseable)controller).close();

            var calls = new FXMLLoader(getClass().getResource("/com/whatsapp/view/screens/calls-view.fxml"));
            Parent stage = calls.load();
            new Scene(stage, 1100, 720);
            Object call = calls.getController();
            var begin = call.getClass().getDeclaredMethod("beginCall", long.class, User.class, String.class, boolean.class);
            begin.setAccessible(true);
            begin.invoke(call, 2L, peer, "AUDIO", false);
            var meeting = call.getClass().getDeclaredField("meetingId");
            meeting.setAccessible(true);
            meeting.setLong(call, 18);
            var expanded = call.getClass().getDeclaredField("chatExpanded");
            expanded.setAccessible(true);
            expanded.setBoolean(call, true);
            var enter = call.getClass().getDeclaredMethod("enter", CallState.class);
            enter.setAccessible(true);
            enter.invoke(call, CallState.OUTGOING_RINGING);
            ((Label)calls.getNamespace().get("meetingTitle")).setText("Design studio");
            @SuppressWarnings("unchecked")
            var list = (javafx.scene.control.ListView<com.whatsapp.model.Message>)calls.getNamespace().get("meetingMessages");
            list.getItems().add(message(1, 2, "Amina Benali", "Are we still meeting at 4 PM?", now, null));
            stage.applyCss();
            stage.layout();
            stage.lookup("#callLayer").setOpacity(1);
            var chat = stage.lookup("#meetingChat");
            assertTrue(chat.isVisible() && chat.isManaged());
            assertTrue(chat.localToScene(chat.getLayoutBounds()).getMaxX() <= stage.lookup("#callLayer")
                    .localToScene(stage.lookup("#callLayer").getLayoutBounds()).getMinX() + 1);
            saveSnapshot(stage, "meeting.png");
            stage.resize(774, 550);
            stage.applyCss();
            stage.layout();
            var hangup = stage.lookup("#endCallButton");
            var bounds = hangup.localToScene(hangup.getLayoutBounds());
            assertTrue(bounds.getMaxX() <= 774 && bounds.getMaxY() <= 550);
            assertTrue(bounds.getMinX() > chat.getBoundsInParent().getMaxX());
            ((Button)stage.lookup("#toggleChat")).fire();
            assertFalse(chat.isManaged());
            ((AutoCloseable)call).close();
            ChatSession.getInstance().setCurrentUser(null);
            return null;
        });
    }

    @Test
    void voicePlayerLoadsPausesAndSeeks() throws Exception {
        // Windows Media Foundation can keep a file handle until the JVM exits.
        var wav = Files.createTempFile(Path.of("target"), "voice-test-", ".wav");
        wav.toFile().deleteOnExit();
        var format = new javax.sound.sampled.AudioFormat(16000, 16, 1, true, false);
        try (var audio = new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(new byte[160000]), format, 80000)) {
            javax.sound.sampled.AudioSystem.write(audio, javax.sound.sampled.AudioFileFormat.Type.WAVE, wav.toFile());
        }
        var ready = new java.util.concurrent.CompletableFuture<Void>();
        var view = onFx(() -> {
            var player = new VoiceMessageView(1, 5000, id -> java.util.concurrent.CompletableFuture.completedFuture(wav), ready::completeExceptionally);
            new Scene(player);
            ((Button)player.lookup(".voice-play-button")).fire();
            return player;
        });
        try {
            var field = VoiceMessageView.class.getDeclaredField("player");
            field.setAccessible(true);
            var player = onFx(() -> (javafx.scene.media.MediaPlayer)field.get(view));
            onFx(() -> {
                if (player.getStatus() == javafx.scene.media.MediaPlayer.Status.PLAYING) ready.complete(null);
                player.setOnPlaying(() -> ready.complete(null));
                return null;
            });
            ready.get(8, TimeUnit.SECONDS);
            var sought = new java.util.concurrent.CompletableFuture<Void>();
            onFx(() -> {
                player.currentTimeProperty().addListener((o, old, time) -> {
                    if (time.toMillis() >= 2950 && time.toMillis() < 3600) sought.complete(null);
                });
                ((javafx.scene.control.Slider)view.lookup(".voice-slider")).setValue(.6);
                return null;
            });
            sought.get(2, TimeUnit.SECONDS);
            var paused = new java.util.concurrent.CompletableFuture<Void>();
            onFx(() -> {
                player.setOnPaused(() -> paused.complete(null));
                view.pause();
                return null;
            });
            paused.get(3, TimeUnit.SECONDS);
        } finally { onFx(() -> { view.dispose(); return null; }); }
    }

    private static com.whatsapp.model.Conversation conversation(long id, String title, java.time.LocalDateTime updatedAt) {
        com.whatsapp.model.Conversation conversation = new com.whatsapp.model.Conversation();
        conversation.setId(id);
        conversation.setTitle(title);
        conversation.setUpdatedAt(updatedAt);
        return conversation;
    }

    private static com.whatsapp.model.Message message(long id, long senderId, String senderName,
                                                      String content, java.time.LocalDateTime sentAt,
                                                      com.whatsapp.model.MessageStatus status) {
        com.whatsapp.model.Message message = new com.whatsapp.model.Message();
        message.setId(id);
        message.setConversationId(1);
        message.setSenderId(senderId);
        message.setSenderName(senderName);
        message.setContent(content);
        message.setSentAt(sentAt);
        message.setStatus(status);
        return message;
    }

    private static void saveSnapshot(Parent root, String fileName) throws Exception {
        var snapshot = root.snapshot(null, null);
        BufferedImage image = new BufferedImage((int) snapshot.getWidth(), (int) snapshot.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, snapshot.getPixelReader().getArgb(x, y));
            }
        }
        Path preview = Path.of("target", "ui-previews", fileName);
        Files.createDirectories(preview.getParent());
        ImageIO.write(image, "png", preview.toFile());
    }

    @Test
    void closingProfileControllerRemovesItsSessionListener() throws Exception {
        onFx(() -> {
            ChatSession session = ChatSession.getInstance();
            session.setCurrentUser(null);
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/com/whatsapp/view/screens/profile-view.fxml"));
            loader.load();
            ProfileController controller = loader.getController();
            Label name = (Label) loader.getNamespace().get("nameLabel");
            assertNotNull(name);
            User first = new User();
            first.setId(1);
            first.setUsername("smoke_one");
            first.setFullName("First User");
            first.setPhoneNumber("+212600000001");
            session.setCurrentUser(first);
            assertEquals("First User", name.getText());
            controller.close();
            User second = new User();
            second.setId(2);
            second.setFullName("Second User");
            session.setCurrentUser(second);
            assertEquals("First User", name.getText(), "A closed screen must stop observing session changes");
            session.setCurrentUser(null);
            return null;
        });
    }

    private static <T> T onFx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(30, TimeUnit.SECONDS);
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) System.clearProperty(key); else System.setProperty(key, value);
    }
}
