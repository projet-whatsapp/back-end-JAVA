package com.whatsapp.ui;

import com.whatsapp.controller.MainViewController;
import com.whatsapp.controller.MessagesController;
import com.whatsapp.controller.ProfileController;
import com.whatsapp.model.User;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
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
                var snapshot = root.snapshot(null, null);
                BufferedImage image = new BufferedImage((int) snapshot.getWidth(), (int) snapshot.getHeight(),
                        BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        image.setRGB(x, y, snapshot.getPixelReader().getArgb(x, y));
                    }
                }
                Path preview = Path.of("target", "ui-preview.png");
                Files.createDirectories(preview.getParent());
                ImageIO.write(image, "png", preview.toFile());
            } else if (resource.equals("screens/messages-view.fxml")) {
                assertInstanceOf(MessagesController.class, controller);
                assertNotNull(loader.getNamespace().get("messageInput"));
                assertNotNull(loader.getNamespace().get("userSelector"));
            } else if (resource.equals("screens/profile-view.fxml")) {
                assertInstanceOf(ProfileController.class, controller);
            }
            if (controller instanceof AutoCloseable closeable) {
                closeable.close();
                closeable.close(); // Cleanup should also be safe when app shutdown follows navigation cleanup.
            }
            return null;
        });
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
