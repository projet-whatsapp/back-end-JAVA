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
            ((Label) messagesLoader.getNamespace().get("connectionLabel")).setText("Connected as @ferdaous");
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

            session.setCurrentUser(null);
            ((AutoCloseable) sidebarLoader.getController()).close();
            ((AutoCloseable) messagesLoader.getController()).close();
            return null;
        });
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
        return task.get(10, TimeUnit.SECONDS);
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) System.clearProperty(key); else System.setProperty(key, value);
    }
}
