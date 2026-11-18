package com.whatsapp.client;

import com.whatsapp.protocol.ChatProtocol;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** A single connection. All socket I/O runs outside the JavaFX application thread. */
public final class ChatClient implements AutoCloseable {
    public interface Listener {
        void onConnected(UUID clientId);
        void onMessage(UUID senderId, String text);
        void onServerResponse(String response);
        void onDisconnected(String reason);
    }

    private final Listener listener;
    private final Socket socket = new Socket();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "chat-writer");
        thread.setDaemon(true);
        return thread;
    });
    private volatile BufferedWriter output;
    private volatile UUID clientId;

    public ChatClient(Listener listener) {
        this.listener = Objects.requireNonNull(listener);
    }

    public UUID getClientId() {
        return clientId;
    }

    public boolean isConnected() {
        return clientId != null && !closed.get();
    }

    public void connect(String host, int port) {
        if (host == null || host.isBlank() || port < 1 || port > 65535) {
            throw new IllegalArgumentException("Enter a server address and a port from 1 to 65535.");
        }
        if (closed.get() || !started.compareAndSet(false, true)) {
            throw new IllegalStateException("Create a new client to reconnect.");
        }
        Thread reader = new Thread(() -> readMessages(host, port), "chat-receiver");
        reader.setDaemon(true);
        reader.start();
    }

    private void readMessages(String host, int port) {
        String reason = "The server closed the connection.";
        try {
            socket.connect(new InetSocketAddress(host, port), 3000);
            // A server that accepts a socket but never sends CONNECTED must not leave us waiting forever.
            socket.setSoTimeout(5000);
            output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String greeting = input.readLine();
            if (greeting == null || !greeting.startsWith("CONNECTED|")) {
                throw new IOException("The server did not send a valid welcome response.");
            }
            clientId = UUID.fromString(greeting.substring("CONNECTED|".length()));
            socket.setSoTimeout(0);
            if (closed.get()) {
                return;
            }
            listener.onConnected(clientId);

            String line;
            while (!closed.get() && (line = input.readLine()) != null) {
                if (line.startsWith("MESSAGE|")) {
                    // Limit the split so a literal | in the message is preserved.
                    String[] parts = line.split("\\|", 3);
                    if (parts.length != 3) {
                        throw new IOException("The server sent an invalid message.");
                    }
                    listener.onMessage(UUID.fromString(parts[1]), parts[2]);
                } else if (line.equals("BYE")) {
                    break;
                } else {
                    listener.onServerResponse(line);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            reason = "Connection failed: " + e.getMessage();
        } finally {
            finish(reason);
        }
    }

    public void sendMessage(String text) {
        ChatProtocol.validateMessage(text);
        sendLine("MESSAGE|" + text);
    }

    public void ping() {
        sendLine("PING");
    }

    private void sendLine(String line) {
        if (closed.get() || clientId == null) {
            throw new IllegalStateException("Connect to the server first.");
        }
        try {
            writer.execute(() -> {
                if (closed.get()) {
                    return;
                }
                try {
                    output.write(line);
                    output.newLine();
                    output.flush();
                } catch (IOException e) {
                    finish("Could not send to the server: " + e.getMessage());
                }
            });
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("The connection has closed.", e);
        }
    }

    @Override
    public void close() {
        finish("Disconnected.");
    }

    private void finish(String reason) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            socket.close(); // Also unblocks a receiver waiting in readLine().
        } catch (IOException ignored) {
            // The connection is already being discarded.
        } finally {
            writer.shutdownNow();
            listener.onDisconnected(reason);
        }
    }
}
