package com.whatsapp.test;

import com.whatsapp.client.ChatClient;
import com.whatsapp.controller.MainViewController;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.whatsapp.test.MessagingIntegrationTest.check;
import static com.whatsapp.test.MessagingIntegrationTest.equal;
import static com.whatsapp.test.MessagingIntegrationTest.take;

/** Run with the project's JavaFX dependencies. An optional directory argument saves layout previews. */
public class MessagesViewIntegrationTest {
    private record View(BorderPane root, Parent messages, MainViewController controller) {
        <T extends Node> T node(String id) {
            @SuppressWarnings("unchecked") T node = (T) messages.lookup("#" + id);
            if (node == null) throw new AssertionError("Missing control: " + id);
            return node;
        }
        int messageCount() { return this.<VBox>node("messageList").getChildren().size(); }
    }

    public static void main(String[] args) throws Exception {
        Platform.startup(() -> {});
        Platform.setImplicitExit(false);
        View view = null;
        try (MessagingIntegrationTest.RunningServer server = new MessagingIntegrationTest.RunningServer()) {
            view = fx(() -> {
                FXMLLoader loader = new FXMLLoader(MessagesViewIntegrationTest.class.getResource("/com/whatsapp/view/layout/main-view.fxml"));
                BorderPane root = loader.load();
                new Scene(root, 1100, 720);
                ((Button) root.lookup("#messagesButton")).fire();
                Parent messages = (Parent) ((StackPane) root.lookup("#contentArea")).getChildren().getFirst();
                root.applyCss();
                root.layout();
                return new View(root, messages, loader.getController());
            });
            testView(view, server, args);
            System.out.println("PASS: JavaFX connect, send/receive, Enter key, validation, navigation, reconnect, and disconnect");
        } finally {
            if (view != null) {
                View loaded = view;
                fx(() -> { loaded.controller.dispose(); return null; });
            }
            Platform.exit();
        }
    }

    private static void testView(View view, MessagingIntegrationTest.RunningServer server, String[] args) throws Exception {
        fx(() -> {
            check(view.<TextField>node("messageField").isDisabled(), "Composer disabled while offline");
            check(view.<Button>node("sendButton").isDisabled(), "Send disabled while offline");
            view.<TextField>node("portField").setText("bad-port");
            view.<Button>node("connectButton").fire();
            check(view.<Label>node("connectionHint").getText().contains("65535"), "Invalid port explained");
            view.<TextField>node("portField").setText(Integer.toString(server.port()));
            view.<Button>node("connectButton").fire();
            return null;
        });
        await(() -> view.<Label>node("connectionStatus").getText().equals("Connected"));
        fx(() -> { view.<Button>node("pingButton").fire(); return null; });
        await(() -> view.<Label>node("connectionHint").getText().contains("test passed"));

        fx(() -> {
            TextField composer = view.node("messageField");
            composer.setText("   ");
            check(view.<Button>node("sendButton").isDisabled(), "Blank messages disabled");
            composer.setText("x".repeat(2001));
            check(view.<Button>node("sendButton").isDisabled(), "Oversize messages disabled");
            composer.setText("Hello! Can you see this message?");
            view.<Button>node("sendButton").fire();
            check(composer.getText().isEmpty(), "Composer clears after sending");
            return null;
        });
        await(() -> view.messageCount() == 1);
        fx(() -> {
            check(view.messages.lookup(".outgoing-message") != null, "Server echo rendered as outgoing");
            check(!view.<VBox>node("emptyState").isVisible(), "Empty state hidden after message");
            return null;
        });

        MessagingIntegrationTest.Events peerEvents = new MessagingIntegrationTest.Events();
        try (ChatClient peer = new ChatClient(peerEvents)) {
            peer.connect("localhost", server.port());
            peerEvents.connected.get(5, TimeUnit.SECONDS);
            peer.ping();
            equal("PONG", take(peerEvents.responses), "Peer ready");
            peer.sendMessage("Yes, it came through! Bonjour | مرحبا 👋");
            await(() -> view.messageCount() == 2);
            fx(() -> {
                check(view.messages.lookup(".incoming-message") != null, "Incoming message bubble rendered");
                ((Button) view.root.lookup("#callsButton")).fire();
                return null;
            });
            peer.sendMessage("You can switch tabs. Your conversation stays connected.");
            await(() -> view.messageCount() == 3);
            fx(() -> {
                ((Button) view.root.lookup("#messagesButton")).fire();
                equal(view.messages, ((StackPane) view.root.lookup("#contentArea")).getChildren().getFirst(), "Messages screen reused");
                view.<TextField>node("messageField").setText("Perfect. Both directions are working.");
                view.<TextField>node("messageField").fireEvent(new ActionEvent());
                return null;
            });
            await(() -> view.messageCount() == 4);
            if (args.length > 0) {
                Path directory = Path.of(args[0]);
                Files.createDirectories(directory);
                fx(() -> {
                    snapshot(view, directory.resolve("messages-1100.png"), 1100, 720);
                    snapshot(view, directory.resolve("messages-850.png"), 850, 550);
                    return null;
                });
            }

            fx(() -> { view.<Button>node("connectButton").fire(); return null; });
            await(() -> view.<Label>node("connectionStatus").getText().equals("Disconnected"));
            fx(() -> { view.<Button>node("connectButton").fire(); return null; });
            await(() -> view.<Label>node("connectionStatus").getText().equals("Connected"));
            fx(() -> {
                view.<TextField>node("messageField").setText("Back after reconnecting.");
                view.<Button>node("sendButton").fire();
                return null;
            });
            await(() -> view.messageCount() == 5);
            server.server.stop();
            await(() -> view.<Label>node("connectionStatus").getText().equals("Disconnected"));
            fx(() -> {
                check(view.<Button>node("sendButton").isDisabled(), "Server shutdown disables sending");
                check(view.<TextField>node("messageField").isDisabled(), "Server shutdown disables composer");
                equal(5, view.messageCount(), "Reconnect preserves local history");
                return null;
            });
        }
    }

    private static void snapshot(View view, Path file, int width, int height) throws Exception {
        view.root.setPrefSize(width, height);
        view.root.resize(width, height);
        view.root.applyCss();
        view.root.layout();
        WritableImage pixels = view.root.snapshot(null, null);
        BufferedImage image = new BufferedImage((int) pixels.getWidth(), (int) pixels.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, pixels.getPixelReader().getArgb(x, y));
            }
        }
        ImageIO.write(image, "png", file.toFile());
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (fx(condition)) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Timed out waiting for the JavaFX view to update");
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try { result.complete(action.call()); }
            catch (Throwable e) { result.completeExceptionally(e); }
        });
        return result.get(10, TimeUnit.SECONDS);
    }
}
