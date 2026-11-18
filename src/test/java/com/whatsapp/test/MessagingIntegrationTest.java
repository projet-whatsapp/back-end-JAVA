package com.whatsapp.test;

import com.whatsapp.client.ChatClient;
import com.whatsapp.protocol.ChatProtocol;
import com.whatsapp.server.Server;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Run this main method in IntelliJ, or use java after mvn test-compile. No external server is needed. */
public class MessagingIntegrationTest {
    record Message(UUID sender, String text) {}

    static final class Events implements ChatClient.Listener {
        final CompletableFuture<UUID> connected = new CompletableFuture<>();
        final CompletableFuture<String> disconnected = new CompletableFuture<>();
        final BlockingQueue<Message> messages = new LinkedBlockingQueue<>();
        final BlockingQueue<String> responses = new LinkedBlockingQueue<>();

        @Override public void onConnected(UUID id) { connected.complete(id); }
        @Override public void onMessage(UUID sender, String text) { messages.add(new Message(sender, text)); }
        @Override public void onServerResponse(String response) { responses.add(response); }
        @Override public void onDisconnected(String reason) { disconnected.complete(reason); }
    }

    static final class RunningServer implements AutoCloseable {
        final Server server = new Server(0);
        final Thread thread = new Thread(server::start, "integration-test-server");

        RunningServer() throws Exception {
            thread.setDaemon(true);
            thread.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (server.getPort() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            check(server.getPort() > 0, "Test server did not start");
        }

        int port() { return server.getPort(); }

        @Override public void close() throws InterruptedException {
            server.stop();
            thread.join(3000);
            check(!thread.isAlive(), "Server accept thread did not stop");
        }
    }

    public static void main(String[] args) throws Exception {
        testRoundTripAndBroadcast();
        testConnectionFailureAndCancellation();
        System.out.println("PASS: All messaging integration checks passed.");
    }

    private static void testRoundTripAndBroadcast() throws Exception {
        try (RunningServer server = new RunningServer()) {
            Events first = new Events();
            Events second = new Events();
            try (ChatClient alice = new ChatClient(first); ChatClient bob = new ChatClient(second)) {
                alice.connect("localhost", server.port());
                bob.connect("localhost", server.port());
                UUID aliceId = first.connected.get(5, TimeUnit.SECONDS);
                UUID bobId = second.connected.get(5, TimeUnit.SECONDS);
                check(!aliceId.equals(bobId), "Clients need distinct IDs");
                alice.ping();
                bob.ping();
                equal("PONG", take(first.responses), "First client ping");
                equal("PONG", take(second.responses), "Second client ping");

                String text = "Bonjour | مرحبا 👋";
                alice.sendMessage(text);
                equal(new Message(aliceId, text), take(first.messages), "Sender receives server echo");
                equal(new Message(aliceId, text), take(second.messages), "Other client receives broadcast");
                bob.sendMessage("Hello back!");
                equal(new Message(bobId, "Hello back!"), take(first.messages), "Reply reaches first client");
                equal(new Message(bobId, "Hello back!"), take(second.messages), "Reply reaches its sender");

                for (String invalid : new String[]{"", "  ", "hello\nQUIT", "hello\rPING", "x".repeat(2001)}) {
                    try {
                        alice.sendMessage(invalid);
                        throw new AssertionError("Invalid message was accepted");
                    } catch (IllegalArgumentException expected) {
                        // Invalid content must not become another wire command.
                    }
                }

                // Concurrent sends must not interleave bytes or drop/duplicate messages.
                Set<Message> expected = new HashSet<>();
                for (int i = 0; i < 20; i++) {
                    alice.sendMessage("A-" + i);
                    bob.sendMessage("B-" + i);
                    expected.add(new Message(aliceId, "A-" + i));
                    expected.add(new Message(bobId, "B-" + i));
                }
                Set<Message> receivedFirst = new HashSet<>();
                Set<Message> receivedSecond = new HashSet<>();
                for (int i = 0; i < expected.size(); i++) {
                    receivedFirst.add(take(first.messages));
                    receivedSecond.add(take(second.messages));
                }
                equal(expected, receivedFirst, "Concurrent broadcasts to first client");
                equal(expected, receivedSecond, "Concurrent broadcasts to second client");

                testRawCommands(server.port());
                server.server.stop();
                first.disconnected.get(5, TimeUnit.SECONDS);
                second.disconnected.get(5, TimeUnit.SECONDS);
                check(!alice.isConnected() && !bob.isConnected(), "Server shutdown must disconnect clients");
            }
        }
        System.out.println("PASS: UTF-8, pipe characters, bidirectional chat, concurrent broadcasts, validation, PING/QUIT, shutdown");
    }

    private static void testRawCommands(int port) throws Exception {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(3000);
            BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter output = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            check(input.readLine().startsWith("CONNECTED|"), "Greeting must be first");
            for (String invalid : new String[]{"MESSAGE|", "MESSAGE|  ", "MESSAGE|" + "x".repeat(ChatProtocol.MAX_MESSAGE_LENGTH + 1)}) {
                output.println(invalid);
                check(input.readLine().startsWith("ERROR|"), "Server should reject invalid message");
            }
            output.println("not-a-command");
            equal("UNKNOWN_COMMAND", input.readLine(), "Unknown command compatibility");
            output.println("PING");
            equal("PONG", input.readLine(), "PING compatibility");
            output.println("QUIT");
            equal("BYE", input.readLine(), "QUIT compatibility");
            equal(null, input.readLine(), "QUIT closes the socket");
        }
    }

    private static void testConnectionFailureAndCancellation() throws Exception {
        int unusedPort;
        try (ServerSocket reservation = new ServerSocket(0)) {
            unusedPort = reservation.getLocalPort();
        }
        Events failure = new Events();
        try (ChatClient client = new ChatClient(failure)) {
            client.connect("localhost", unusedPort);
            check(failure.disconnected.get(5, TimeUnit.SECONDS).startsWith("Connection failed:"), "Connection refusal reported");
            check(!failure.connected.isDone(), "Refused connection cannot report success");
        }

        // A server accepts the socket but does not greet us. Cancel must still unblock readLine.
        try (ServerSocket silentServer = new ServerSocket(0)) {
            silentServer.setSoTimeout(3000);
            Events cancelled = new Events();
            try (ChatClient client = new ChatClient(cancelled)) {
                client.connect("localhost", silentServer.getLocalPort());
                try (Socket accepted = silentServer.accept()) {
                    accepted.setSoTimeout(3000);
                    client.close();
                    equal("Disconnected.", cancelled.disconnected.get(3, TimeUnit.SECONDS), "Cancel response");
                    equal(-1, accepted.getInputStream().read(), "Cancel closes pending handshake socket");
                }
            }
        }

        try (ServerSocket wrongServer = new ServerSocket(0)) {
            wrongServer.setSoTimeout(3000);
            Events invalidGreeting = new Events();
            try (ChatClient client = new ChatClient(invalidGreeting)) {
                client.connect("localhost", wrongServer.getLocalPort());
                try (Socket accepted = wrongServer.accept()) {
                    new PrintWriter(accepted.getOutputStream(), true, StandardCharsets.UTF_8).println("INVALID");
                    check(invalidGreeting.disconnected.get(3, TimeUnit.SECONDS).contains("valid welcome"), "Reject invalid greeting");
                }
            }
        }
        System.out.println("PASS: Connection refusal, cancel during handshake, invalid server response");
    }

    static <T> T take(BlockingQueue<T> queue) throws InterruptedException {
        T result = queue.poll(5, TimeUnit.SECONDS);
        check(result != null, "Timed out waiting for a socket response");
        return result;
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void equal(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message + ": expected " + expected + ", got " + actual);
        }
    }
}
