package com.whatsapp.client;

import com.whatsapp.protocol.Protocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ChatClientTest {
    @Test
    void pendingRequestFailsOnEofAndTheSameClientCanReconnect() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
             ChatClient client = new ChatClient("127.0.0.1", server.getLocalPort())) {
            CountDownLatch disconnected = new CountDownLatch(1);
            client.addDisconnectListener(reason -> disconnected.countDown());
            CompletableFuture<Void> serving = CompletableFuture.runAsync(() -> {
                try {
                    try (Socket first = server.accept()) {
                        PrintWriter output = writer(first);
                        output.println("CONNECTED|first");
                        assertNotNull(reader(first).readLine());
                        // Close without replying to the queued request.
                    }
                    try (Socket second = server.accept()) {
                        PrintWriter output = writer(second);
                        output.println("CONNECTED|second");
                        BufferedReader input = reader(second);
                        Protocol.Envelope request = Protocol.JSON.fromJson(input.readLine(), Protocol.Envelope.class);
                        output.println(Protocol.JSON.toJson(Protocol.Envelope.response(request, List.of())));
                        input.readLine(); // Keep the new connection alive until client.close().
                    }
                } catch (IOException exception) {
                    throw new RuntimeException(exception);
                }
            });
            client.connect().get(5, TimeUnit.SECONDS);
            ExecutionException error = assertThrows(ExecutionException.class,
                    () -> client.listUsers().get(5, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, error.getCause());
            assertTrue(disconnected.await(5, TimeUnit.SECONDS));
            assertFalse(client.isConnected());
            client.connect().get(5, TimeUnit.SECONDS);
            assertTrue(client.listUsers().get(5, TimeUnit.SECONDS).isEmpty());
            assertTrue(client.isConnected());
            client.close();
            serving.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void explicitCloseFailsOutstandingRequestsAndPreventsReconnect() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
             ChatClient client = new ChatClient("127.0.0.1", server.getLocalPort())) {
            CountDownLatch requestReceived = new CountDownLatch(1);
            CompletableFuture<Void> serving = CompletableFuture.runAsync(() -> {
                try (Socket peer = server.accept()) {
                    writer(peer).println("CONNECTED|pending");
                    BufferedReader input = reader(peer);
                    assertNotNull(input.readLine());
                    requestReceived.countDown();
                    input.readLine();
                } catch (IOException exception) {
                    throw new RuntimeException(exception);
                }
            });
            client.connect().get(5, TimeUnit.SECONDS);
            var pending = client.listUsers();
            assertTrue(requestReceived.await(5, TimeUnit.SECONDS));
            client.close();
            assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> client.connect().get(5, TimeUnit.SECONDS));
            serving.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void connectionCanBeRetriedAfterInitialRefusal() throws Exception {
        int port;
        try (ServerSocket reservation = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            port = reservation.getLocalPort();
        }
        try (ChatClient client = new ChatClient("127.0.0.1", port)) {
            assertThrows(ExecutionException.class, () -> client.connect().get(5, TimeUnit.SECONDS));
            try (ServerSocket server = new ServerSocket(port, 4, InetAddress.getLoopbackAddress())) {
                CompletableFuture<Void> serving = CompletableFuture.runAsync(() -> {
                    try (Socket peer = server.accept()) {
                        writer(peer).println("CONNECTED|retry");
                        reader(peer).readLine();
                    } catch (IOException exception) {
                        throw new RuntimeException(exception);
                    }
                });
                client.connect().get(5, TimeUnit.SECONDS);
                assertTrue(client.isConnected());
                client.close();
                serving.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void boundedFramesRejectTruncationAndOversizedInput() throws Exception {
        assertEquals("hello", Protocol.readFrame(new BufferedReader(new StringReader("hello\r\n")), 6));
        assertThrows(IOException.class,
                () -> Protocol.readFrame(new BufferedReader(new StringReader("too long\n")), 3));
        assertThrows(IOException.class,
                () -> Protocol.readFrame(new BufferedReader(new StringReader("unfinished")), 20));
    }

    @Test
    void jsonRoundTripsDatabaseTimestampsAndMultilineText() {
        LocalDateTime time = LocalDateTime.of(2026, 12, 10, 10, 20, 30);
        assertEquals(time, Protocol.JSON.fromJson(Protocol.JSON.toJson(time), LocalDateTime.class));
        String text = "Bonjour\nمرحبا 👋 | <>&";
        String encoded = Protocol.JSON.toJson(text);
        assertFalse(encoded.contains("\n"));
        assertEquals(text, Protocol.JSON.fromJson(encoded, String.class));
    }

    private static PrintWriter writer(Socket socket) throws IOException {
        return new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
    }

    private static BufferedReader reader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }
}
