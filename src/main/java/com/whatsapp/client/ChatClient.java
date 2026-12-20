package com.whatsapp.client;

import com.google.gson.reflect.TypeToken;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.protocol.Protocol.Envelope;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Type;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.file.Files;
import com.whatsapp.model.FileType;

/** Asynchronous socket gateway. UI listeners dispatch their updates onto the JavaFX thread. */
public class ChatClient implements AutoCloseable {
    private static final Type USERS = new TypeToken<List<User>>() { }.getType();
    private static final Type CONVERSATIONS = new TypeToken<List<Conversation>>() { }.getType();
    private static final Type MESSAGES = new TypeToken<List<Message>>() { }.getType();
    private final String host;
    private final int port;
    private static final int MEDIA_PORT = 5001;
    private final Object lifecycleLock = new Object();
    private final ExecutorService writerExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "chat-client-writer");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, CompletableFuture<Envelope>> pending = new ConcurrentHashMap<>();
    private final List<Consumer<Message>> messageListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> disconnectListeners = new CopyOnWriteArrayList<>();
    private Socket socket;
    private BufferedWriter output;
    private volatile boolean connected;
    private volatile boolean closed;
    private volatile long generation;
    private CompletableFuture<Void> connecting;

    public ChatClient() {
        this(Protocol.setting("chat.server.host", "CHAT_SERVER_HOST", "127.0.0.1"),
                Integer.parseInt(Protocol.setting("chat.server.port", "CHAT_SERVER_PORT", "5000")));
    }

    public ChatClient(String host, int port) {
        this.host = Objects.requireNonNull(host);
        if (port <= 0 || port > 65_535) { throw new IllegalArgumentException("Invalid server port."); }
        this.port = port;
    }

    public CompletableFuture<Void> connect() {
        synchronized (lifecycleLock) {
            if (closed) { return CompletableFuture.failedFuture(new IOException("This client is closed.")); }
            if (connected) { return CompletableFuture.completedFuture(null); }
            if (connecting != null) { return connecting; }
            long session = ++generation;
            CompletableFuture<Void> attempt = new CompletableFuture<>();
            connecting = attempt;
            writerExecutor.execute(() -> openConnection(session, attempt));
            return attempt;
        }
    }

    private void openConnection(long session, CompletableFuture<Void> attempt) {
        try {
            Socket candidate = new Socket();
            synchronized (lifecycleLock) {
                if (closed || generation != session) { candidate.close(); return; }
                socket = candidate;
            }
            candidate.connect(new InetSocketAddress(host, port), 5_000);
            candidate.setTcpNoDelay(true);
            candidate.setSoTimeout(5_000);
            BufferedReader input = new BufferedReader(new InputStreamReader(candidate.getInputStream(), StandardCharsets.UTF_8));
            String greeting = Protocol.readFrame(input, 1_024);
            if (greeting == null || !greeting.startsWith("CONNECTED|")) {
                throw new IOException("The selected server did not send a chat greeting.");
            }
            candidate.setSoTimeout(0);
            synchronized (lifecycleLock) {
                if (closed || generation != session) { candidate.close(); return; }
                output = new BufferedWriter(new OutputStreamWriter(candidate.getOutputStream(), StandardCharsets.UTF_8));
                connected = true;
                connecting = null;
            }
            Thread.ofVirtual().name("chat-client-reader").start(() -> readMessages(input, session));
            attempt.complete(null);
        } catch (IOException | RuntimeException exception) {
            disconnect(session, "Cannot connect to the chat server at " + host + ":" + port + ".", exception, false);
            attempt.completeExceptionally(exception);
        }
    }

    private void readMessages(BufferedReader input, long session) {
        try (input) {
            String frame;
            while ((frame = Protocol.readFrame(input, Protocol.MAX_RESPONSE_LENGTH)) != null) {
                if (generation != session) { return; }
                Envelope response = Protocol.JSON.fromJson(frame, Envelope.class);
                if (response == null || response.type() == null) {
                    throw new IOException("The server sent an invalid response.");
                }
                if (response.requestId() != null) {
                    CompletableFuture<Envelope> future = pending.remove(response.requestId());
                    if (future != null) {
                        if (response.success()) {
                            future.complete(response);
                        } else {
                            future.completeExceptionally(new IllegalStateException(
                                    response.error() == null ? "The request failed." : response.error()));
                        }
                    }
                } else if ("MESSAGE_RECEIVED".equals(response.type())) {
                    Message message = Protocol.JSON.fromJson(response.payload(), Message.class);
                    if (message != null) {
                        for (Consumer<Message> listener : messageListeners) {
                            try { listener.accept(message); } catch (RuntimeException ignored) { }
                        }
                    }
                }
            }
            disconnect(session, "Disconnected from the chat server.", new IOException("The server closed the connection."), false);
        } catch (IOException | RuntimeException exception) {
            disconnect(session, "The connection to the chat server was lost.", exception, false);
        }
    }

    private <T> CompletableFuture<T> request(String command, Object payload, Type responseType) {
        String id = UUID.randomUUID().toString();
        String frame = Protocol.JSON.toJson(Envelope.request(id, command, payload));
        if (frame.length() > Protocol.MAX_REQUEST_LENGTH) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("The request is too large."));
        }
        CompletableFuture<Envelope> response = new CompletableFuture<>();
        synchronized (lifecycleLock) {
            if (!isConnected()) {
                return CompletableFuture.failedFuture(new IOException("Connect to the chat server first."));
            }
            long session = generation;
            BufferedWriter writer = output;
            pending.put(id, response);
            response.orTimeout(15, TimeUnit.SECONDS).whenComplete((value, failure) -> pending.remove(id));
            try {
                writerExecutor.execute(() -> {
                    if (!isConnected() || generation != session) {
                        response.completeExceptionally(new IOException("The connection is closed."));
                        return;
                    }
                    try {
                        writer.write(frame);
                        writer.newLine();
                        writer.flush();
                    } catch (IOException | RuntimeException exception) {
                        disconnect(session, "The request could not be sent because the connection was lost.", exception, false);
                    }
                });
            } catch (RejectedExecutionException exception) {
                response.completeExceptionally(new IOException("The connection is closed.", exception));
            }
        }
        return response.thenApply(envelope -> Protocol.JSON.fromJson(envelope.payload(), responseType));
    }

    public CompletableFuture<List<User>> listUsers() { return request("LIST_USERS", Map.of(), USERS); }
    public CompletableFuture<User> login(String identifier, String password) {
        return request("LOGIN", Map.of("identifier", Objects.requireNonNull(identifier),
                "password", Objects.requireNonNull(password)), User.class);
    }
    public CompletableFuture<User> register(String fullName, String username, String phoneNumber, String password) {
        return request("REGISTER", Map.of("fullName", Objects.requireNonNull(fullName),
                "username", Objects.requireNonNull(username),
                "phoneNumber", Objects.requireNonNull(phoneNumber),
                "password", Objects.requireNonNull(password)), User.class);
    }
    public CompletableFuture<Void> logout() { return request("LOGOUT", Map.of(), Void.class); }
    public CompletableFuture<User> selectUser(long userId) { return request("SELECT_USER", Map.of("userId", userId), User.class); }
    public CompletableFuture<List<User>> listContacts() { return request("LIST_CONTACTS", Map.of(), USERS); }
    public CompletableFuture<User> addContact(String identity) {
        return request("ADD_CONTACT", Map.of("identity", Objects.requireNonNull(identity)), User.class);
    }
    public CompletableFuture<List<Conversation>> listConversations() { return request("LIST_CONVERSATIONS", Map.of(), CONVERSATIONS); }
    public CompletableFuture<Conversation> openDirectConversation(long contactUserId) {
        return request("OPEN_CONVERSATION", Map.of("contactUserId", contactUserId), Conversation.class);
    }
    public CompletableFuture<List<Message>> listMessages(long conversationId) {
        return request("LIST_MESSAGES", Map.of("conversationId", conversationId), MESSAGES);
    }
    public CompletableFuture<Message> sendMessage(long conversationId, String content) {
        return request("SEND_MESSAGE", Map.of("conversationId", conversationId, "content", Objects.requireNonNull(content)), Message.class);
    }

    public CompletableFuture<Message> sendAttachment(
            long conversationId, File file, FileType fileType) {

        return CompletableFuture.supplyAsync(() -> {
            try {
                Objects.requireNonNull(file);
                Objects.requireNonNull(fileType);

                if (!file.isFile() || !file.canRead()) {
                    throw new IOException("File not found or cannot be read.");
                }

                if (fileType != FileType.IMAGE
                        && fileType != FileType.VIDEO
                        && fileType != FileType.FILE) {
                    throw new IllegalArgumentException("Unsupported file type.");
                }

                long fileSize = file.length();

                if (fileSize <= 0 || fileSize > 100L * 1024 * 1024) {
                    throw new IOException("File size must be between 1 byte and 100 MB.");
                }

                String storedName;

                try (Socket mediaSocket = new Socket()) {
                    mediaSocket.connect(new InetSocketAddress(host, MEDIA_PORT), 5000);
                    mediaSocket.setSoTimeout(30000);

                    try (DataOutputStream output =
                                 new DataOutputStream(mediaSocket.getOutputStream());
                         DataInputStream input =
                                 new DataInputStream(mediaSocket.getInputStream())) {

                        output.writeUTF(file.getName());
                        output.writeUTF(fileType.name());
                        output.writeLong(fileSize);

                        Files.copy(file.toPath(), output);
                        output.flush();

                        String status = input.readUTF();

                        if (!"SUCCESS".equals(status)) {
                            throw new IOException("Media upload failed.");
                        }

                        storedName = input.readUTF();
                    }
                }

                String mimeType = Files.probeContentType(file.toPath());

                if (mimeType == null) {
                    mimeType = "application/octet-stream";
                }

                return Map.of(
                        "conversationId", conversationId,
                        "fileName", file.getName(),
                        "storedName", storedName,
                        "fileType", fileType.name(),
                        "mimeType", mimeType,
                        "fileSize", fileSize
                );

            } catch (IOException exception) {
                throw new java.util.concurrent.CompletionException(exception);
            }
        }).thenCompose(payload ->
                request("SEND_ATTACHMENT", payload, Message.class)
        );
    }
    public CompletableFuture<File> downloadAttachment(
            String storedName, File destination) {

        return CompletableFuture.supplyAsync(() -> {
            try {
                Objects.requireNonNull(storedName);
                Objects.requireNonNull(destination);

                try (Socket mediaSocket = new Socket()) {
                    mediaSocket.connect(
                            new InetSocketAddress(host, MEDIA_PORT), 5000
                    );
                    mediaSocket.setSoTimeout(30000);

                    try (DataOutputStream output =
                                 new DataOutputStream(mediaSocket.getOutputStream());
                         DataInputStream input =
                                 new DataInputStream(mediaSocket.getInputStream())) {

                        output.writeUTF("DOWNLOAD");
                        output.writeUTF(storedName);
                        output.flush();

                        String status = input.readUTF();

                        if (!"SUCCESS".equals(status)) {
                            throw new IOException("Download failed.");
                        }

                        long size = input.readLong();

                        if (size <= 0 || size > 100L * 1024 * 1024) {
                            throw new IOException("Invalid file size.");
                        }

                        try (var fileOutput =
                                     Files.newOutputStream(destination.toPath())) {

                            byte[] buffer = new byte[8192];
                            long remaining = size;

                            while (remaining > 0) {
                                int count = input.read(
                                        buffer, 0,
                                        (int) Math.min(buffer.length, remaining)
                                );

                                if (count == -1) {
                                    throw new IOException("Incomplete download.");
                                }

                                fileOutput.write(buffer, 0, count);
                                remaining -= count;
                            }
                        }
                    }
                }

                return destination;

            } catch (IOException exception) {
                throw new java.util.concurrent.CompletionException(exception);
            }
        });
    }
    public void addMessageListener(Consumer<Message> listener) { messageListeners.add(Objects.requireNonNull(listener)); }
    public CompletableFuture<Void> markRead(long conversationId) {
        return request("MARK_READ", Map.of("conversationId", conversationId), Object.class).thenApply(ignored -> null);
    }
    public CompletableFuture<Void> deleteMessage(long messageId) {
        return request("DELETE_MESSAGE", Map.of("messageId", messageId), Object.class).thenApply(ignored -> null);
    }
    public void removeMessageListener(Consumer<Message> listener) { messageListeners.remove(listener); }
    public void addDisconnectListener(Consumer<String> listener) { disconnectListeners.add(Objects.requireNonNull(listener)); }
    public void removeDisconnectListener(Consumer<String> listener) { disconnectListeners.remove(listener); }
    public boolean isConnected() { return connected && !closed; }

    private void disconnect(long session, String reason, Throwable cause, boolean permanent) {
        List<CompletableFuture<Envelope>> requests;
        CompletableFuture<Void> attempt;
        synchronized (lifecycleLock) {
            if (closed || (!permanent && generation != session)) { return; }
            ++generation;
            closed = permanent;
            connected = false;
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) { }
            }
            socket = null;
            output = null;
            attempt = connecting;
            connecting = null;
            requests = List.copyOf(pending.values());
            pending.clear();
        }
        if (attempt != null) { attempt.completeExceptionally(cause); }
        requests.forEach(future -> future.completeExceptionally(cause));
        if (permanent) { writerExecutor.shutdownNow(); }
        for (Consumer<String> listener : disconnectListeners) {
            try { listener.accept(reason); } catch (RuntimeException ignored) { }
        }
    }

    @Override
    public void close() { disconnect(generation, "Connection closed.", new IOException("The connection was closed."), true); }
}
