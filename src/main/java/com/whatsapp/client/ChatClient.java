package com.whatsapp.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.protocol.Protocol.Envelope;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.lang.reflect.Type;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import com.whatsapp.model.FileType;
import java.io.File;
import java.io.DataInputStream;
import java.io.DataOutputStream;
/**
 * Asynchronous socket gateway.
 * UI listeners dispatch their updates onto the JavaFX thread.
 */
public class ChatClient implements AutoCloseable {

    private static final Type USERS =
            new TypeToken<List<User>>() { }.getType();

    private static final Type CONVERSATIONS =
            new TypeToken<List<Conversation>>() { }.getType();

    private static final Type MESSAGES =
            new TypeToken<List<Message>>() { }.getType();

    // --- SCRUM-20: voice transfer limits (the server remains the reference) ---
    private static final long VOICE_MAX_BYTES = 6_000_000L;
    private static final int VOICE_UPLOAD_CHUNK_BYTES = 32 * 1024;
    private static final int VOICE_DOWNLOAD_CHUNK_BYTES = 192 * 1024;

    private final String host;
    private final int port;
    private final int mediaPort;

    private final Object lifecycleLock = new Object();

    private final ExecutorService writerExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "chat-client-writer");
                thread.setDaemon(true);
                return thread;
            });

    /**
     * SCRUM-20: voice uploads/downloads run on their own virtual threads, so they
     * can block while waiting for responses without ever blocking writerExecutor
     * or the JavaFX thread. Other requests (text, calls) keep flowing in between chunks.
     */
    private final ExecutorService transferExecutor =
            Executors.newVirtualThreadPerTaskExecutor();

    /** SCRUM-20: one download per attachment, shared by every player that asks for it. */
    private final Map<Long, CompletableFuture<Path>> voiceCache =
            new ConcurrentHashMap<>();

    private final Object cacheLock = new Object();
    private Path voiceCacheDir;

    private final Map<String, CompletableFuture<Envelope>> pending =
            new ConcurrentHashMap<>();

    private final List<Consumer<Message>> messageListeners =
            new CopyOnWriteArrayList<>();

    private final List<Consumer<Envelope>> eventListeners =
            new CopyOnWriteArrayList<>();

    private final List<Consumer<String>> disconnectListeners =
            new CopyOnWriteArrayList<>();

    private Socket socket;
    private BufferedWriter output;

    private volatile boolean connected;
    private volatile boolean closed;
    private volatile long generation;

    private CompletableFuture<Void> connecting;

    public ChatClient() {
        this(
                Protocol.setting("chat.server.host", "CHAT_SERVER_HOST", "127.0.0.1"),
                Integer.parseInt(
                        Protocol.setting("chat.server.port", "CHAT_SERVER_PORT", "5000")
                )
        );
    }

    public ChatClient(String host, int port) {
        this(host, port, 5001);
    }

    public ChatClient(String host, int port, int mediaPort) {
        if (mediaPort < 1 || mediaPort > 65535) throw new IllegalArgumentException("Invalid media port.");
        this.mediaPort = mediaPort;
        this.host = Objects.requireNonNull(host);

        if (port <= 0 || port > 65_535) {
            throw new IllegalArgumentException("Invalid server port.");
        }

        this.port = port;
    }

    public CompletableFuture<Void> connect() {
        synchronized (lifecycleLock) {
            if (closed) {
                return CompletableFuture.failedFuture(
                        new IOException("This client is closed.")
                );
            }

            if (connected) {
                return CompletableFuture.completedFuture(null);
            }

            if (connecting != null) {
                return connecting;
            }

            long session = ++generation;

            CompletableFuture<Void> attempt = new CompletableFuture<>();
            connecting = attempt;

            writerExecutor.execute(() -> openConnection(session, attempt));

            return attempt;
        }
    }

    private void openConnection(
            long session,
            CompletableFuture<Void> attempt
    ) {
        try {
            Socket candidate = new Socket();

            synchronized (lifecycleLock) {
                if (closed || generation != session) {
                    candidate.close();
                    return;
                }

                socket = candidate;
            }

            candidate.connect(new InetSocketAddress(host, port), 5_000);
            candidate.setTcpNoDelay(true);
            candidate.setSoTimeout(5_000);

            BufferedReader input = new BufferedReader(
                    new InputStreamReader(
                            candidate.getInputStream(),
                            StandardCharsets.UTF_8
                    )
            );

            String greeting = Protocol.readFrame(input, 1_024);

            if (greeting == null || !greeting.startsWith("CONNECTED|")) {
                throw new IOException(
                        "The selected server did not send a chat greeting."
                );
            }

            candidate.setSoTimeout(0);

            synchronized (lifecycleLock) {
                if (closed || generation != session) {
                    candidate.close();
                    return;
                }

                output = new BufferedWriter(
                        new OutputStreamWriter(
                                candidate.getOutputStream(),
                                StandardCharsets.UTF_8
                        )
                );

                connected = true;
                connecting = null;
            }

            Thread.ofVirtual()
                    .name("chat-client-reader")
                    .start(() -> readMessages(input, session));

            attempt.complete(null);

        } catch (IOException | RuntimeException exception) {
            disconnect(
                    session,
                    "Cannot connect to the chat server at " + host + ":" + port + ".",
                    exception,
                    false
            );

            attempt.completeExceptionally(exception);
        }
    }

    private void readMessages(BufferedReader input, long session) {
        try (input) {
            String frame;

            while ((frame = Protocol.readFrame(
                    input,
                    Protocol.MAX_RESPONSE_LENGTH
            )) != null) {

                if (generation != session) {
                    return;
                }

                Envelope response = Protocol.JSON.fromJson(
                        frame,
                        Envelope.class
                );

                if (response == null || response.type() == null) {
                    throw new IOException(
                            "The server sent an invalid response."
                    );
                }

                if (response.requestId() != null) {

                    CompletableFuture<Envelope> future =
                            pending.remove(response.requestId());

                    if (future != null) {
                        if (response.success()) {
                            future.complete(response);
                        } else {
                            future.completeExceptionally(
                                    new IllegalStateException(
                                            response.error() == null
                                                    ? "The request failed."
                                                    : response.error()
                                    )
                            );
                        }
                    }

                } else {

                    if ("MESSAGE_RECEIVED".equals(response.type())) {
                        Message message = Protocol.JSON.fromJson(
                                response.payload(),
                                Message.class
                        );

                        if (message != null) {
                            for (Consumer<Message> listener : messageListeners) {
                                try {
                                    listener.accept(message);
                                } catch (RuntimeException ignored) {
                                }
                            }
                        }
                    }

                    for (Consumer<Envelope> listener : eventListeners) {
                        try {
                            listener.accept(response);
                        } catch (RuntimeException exception) {
                            // Ne pas masquer silencieusement une erreur de listener :
                            // elle peut expliquer pourquoi une invitation d'appel
                            // n'est pas affichée dans l'interface.
                            System.err.printf(
                                    "[ChatClient] Event listener failed for %s: %s%n",
                                    response.type(),
                                    exception.getMessage()
                            );
                            exception.printStackTrace(System.err);
                        }
                    }
                }
            }

            disconnect(
                    session,
                    "Disconnected from the chat server.",
                    new IOException("The server closed the connection."),
                    false
            );

        } catch (IOException | RuntimeException exception) {
            disconnect(
                    session,
                    "The connection to the chat server was lost.",
                    exception,
                    false
            );
        }
    }

    private <T> CompletableFuture<T> request(
            String command,
            Object payload,
            Type responseType
    ) {
        String id = UUID.randomUUID().toString();

        String frame = Protocol.JSON.toJson(
                Envelope.request(id, command, payload)
        );

        if (frame.length() > Protocol.MAX_REQUEST_LENGTH) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("The request is too large.")
            );
        }

        CompletableFuture<Envelope> response = new CompletableFuture<>();

        synchronized (lifecycleLock) {

            if (!isConnected()) {
                return CompletableFuture.failedFuture(
                        new IOException("Connect to the chat server first.")
                );
            }

            long session = generation;
            BufferedWriter writer = output;

            pending.put(id, response);

            response.orTimeout(15, TimeUnit.SECONDS)
                    .whenComplete((value, failure) -> pending.remove(id));

            try {
                writerExecutor.execute(() -> {

                    if (!isConnected() || generation != session) {
                        response.completeExceptionally(
                                new IOException("The connection is closed.")
                        );
                        return;
                    }

                    try {
                        writer.write(frame);
                        writer.newLine();
                        writer.flush();

                    } catch (IOException | RuntimeException exception) {
                        disconnect(
                                session,
                                "The request could not be sent because the connection was lost.",
                                exception,
                                false
                        );
                    }
                });

            } catch (RejectedExecutionException exception) {
                response.completeExceptionally(
                        new IOException("The connection is closed.", exception)
                );
            }
        }

        return response.thenApply(
                envelope -> Protocol.JSON.fromJson(
                        envelope.payload(),
                        responseType
                )
        );
    }

    // =========================================================
    // USERS
    // =========================================================

    public CompletableFuture<List<User>> listUsers() {
        return request("LIST_USERS", Map.of(), USERS);
    }

    public CompletableFuture<User> selectUser(long userId) {
        authenticatedId = 0;
        return request(
                "SELECT_USER",
                Map.of("userId", userId),
                User.class
        );
    }

    // =========================================================
    // AUTHENTICATION
    // =========================================================

    private volatile long authenticatedId;
    public boolean signedInAs(long id) { return id > 0 && authenticatedId == id && isConnected(); }

    public CompletableFuture<User> login(
            String identifier,
            String password
    ) {
        if (identifier == null || identifier.isBlank()) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException(
                            "Enter your username or phone number."
                    )
            );
        }

        if (password == null || password.isEmpty()) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Enter your password.")
            );
        }

        return this.<User>request(
                "LOGIN",
                Map.of(
                        "identifier", identifier.trim(),
                        "password", password
                ),
                User.class
        ).thenApply(user -> {
            authenticatedId = user.getId();
            return user;
        });
    }

    public CompletableFuture<User> register(
            String fullName,
            String username,
            String phoneNumber,
            String password
    ) {
        if (fullName == null || username == null
                || phoneNumber == null || password == null) {

            return CompletableFuture.failedFuture(
                    new IllegalArgumentException(
                            "All registration fields are required."
                    )
            );
        }

        return request(
                "REGISTER",
                Map.of(
                        "fullName", fullName.trim(),
                        "username", username.trim(),
                        "phoneNumber", phoneNumber.trim(),
                        "password", password
                ),
                User.class
        );
    }

    public CompletableFuture<Void> logout() {
        return request(
                "LOGOUT",
                Map.of(),
                JsonObject.class
        ).thenApply(response -> { authenticatedId = 0; return null; });
    }

    public CompletableFuture<User> updateProfile(
            String fullName,
            String username,
            String phoneNumber
    ) {
        if (fullName == null || username == null || phoneNumber == null) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException(
                            "Full name, username, and phone number are required."
                    )
            );
        }

        return request(
                "UPDATE_PROFILE",
                Map.of(
                        "fullName", fullName.trim(),
                        "username", username.trim(),
                        "phoneNumber", phoneNumber.trim()
                ),
                User.class
        );
    }

    // =========================================================
    // CONTACTS
    // =========================================================

    public CompletableFuture<List<User>> listContacts() {
        return request("LIST_CONTACTS", Map.of(), USERS);
    }

    public CompletableFuture<User> addContact(String identity) {
        return request(
                "ADD_CONTACT",
                Map.of("identity", Objects.requireNonNull(identity)),
                User.class
        );
    }

    // =========================================================
    // CONVERSATIONS
    // =========================================================

    public CompletableFuture<List<Conversation>> listConversations() {
        return request(
                "LIST_CONVERSATIONS",
                Map.of(),
                CONVERSATIONS
        );
    }

    public CompletableFuture<Long> saveGroup(com.whatsapp.model.GroupEdit edit) {
        return request("SAVE_GROUP", edit, Long.class);
    }

    public CompletableFuture<Long> leaveGroup(long conversationId) {
        return request("LEAVE_GROUP", Map.of("conversationId", conversationId), Long.class);
    }

    public CompletableFuture<Conversation> openDirectConversation(
            long contactUserId
    ) {
        return request(
                "OPEN_CONVERSATION",
                Map.of("contactUserId", contactUserId),
                Conversation.class
        );
    }

    // =========================================================
    // MESSAGES
    // =========================================================

    public CompletableFuture<List<Message>> listMessages(
            long conversationId
    ) {
        return request(
                "LIST_MESSAGES",
                Map.of("conversationId", conversationId),
                MESSAGES
        );
    }

    public CompletableFuture<Message> sendMessage(
            long conversationId,
            String content
    ) {
        return request(
                "SEND_MESSAGE",
                Map.of(
                        "conversationId", conversationId,
                        "content", Objects.requireNonNull(content)
                ),
                Message.class
        );
    }

    public CompletableFuture<Void> setViewing(long conversationId) {
        return request("SET_VIEWING", Map.of("conversationId", conversationId), Object.class).thenApply(ignored -> null);
    }
    public CompletableFuture<Void> markRead(long conversationId) {
        if (conversationId <= 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Invalid conversation id.")
            );
        }

        return request(
                "MARK_READ",
                Map.of("conversationId", conversationId),
                JsonObject.class
        ).thenApply(ignored -> null);
    }
    public CompletableFuture<Void> deleteMessage(long conversationId, long messageId, boolean everyone) {
        return request(everyone ? "DELETE_MESSAGE" : "HIDE_MESSAGE",
                Map.of("conversationId", conversationId, "messageId", messageId), Object.class)
                .thenApply(ignored -> null);
    }

    public CompletableFuture<Void> deleteMessage(long messageId) {
        return request(
                "DELETE_MESSAGE",
                Map.of("messageId", messageId),
                Object.class
        ).thenApply(ignored -> null);
    }

    // =========================================================
    // SCRUM-20 : VOICE MESSAGES
    // =========================================================

    /**
     * Uploads a recorded WAV file in 32 KB chunks (Base64 inside normal JSON frames),
     * then asks the server to create the voice message.
     * The server broadcasts MESSAGE_RECEIVED to the members, and the returned Message
     * is the saved one. Works on a background thread: safe to call from the JavaFX thread.
     */
    public CompletableFuture<Message> sendVoiceMessage(
            long conversationId,
            Path wavFile
    ) {
        if (conversationId <= 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Invalid conversation id.")
            );
        }

        Objects.requireNonNull(wavFile);

        try {
            return CompletableFuture.supplyAsync(
                    () -> uploadVoice(conversationId, wavFile),
                    transferExecutor
            );

        } catch (RejectedExecutionException exception) {
            return CompletableFuture.failedFuture(
                    new IOException("The connection is closed.", exception)
            );
        }
    }


    private Message uploadVoice(long conversationId, Path wavFile) {

        String uploadId = null;

        try {
            long total = Files.size(wavFile);

            if (total <= 44 || total > VOICE_MAX_BYTES) {
                throw new IllegalArgumentException(
                        "The voice message is empty or too large."
                );
            }

            JsonObject started = this.<JsonObject>request(
                    "VOICE_UPLOAD_START",
                    Map.of(
                            "conversationId", conversationId,
                            "totalSize", total
                    ),
                    JsonObject.class
            ).join();

            uploadId = started.get("uploadId").getAsString();

            int chunkSize = Math.min(
                    started.get("chunkSize").getAsInt(),
                    VOICE_UPLOAD_CHUNK_BYTES
            );

            try (InputStream in = Files.newInputStream(wavFile)) {

                byte[] buffer = new byte[chunkSize];
                long index = 0;
                int read;

                while ((read = in.readNBytes(buffer, 0, chunkSize)) > 0) {

                    byte[] part = read == buffer.length
                            ? buffer
                            : Arrays.copyOf(buffer, read);

                    this.<JsonObject>request(
                            "VOICE_UPLOAD_CHUNK",
                            Map.of(
                                    "uploadId", uploadId,
                                    "index", index,
                                    "data", Base64.getEncoder()
                                            .encodeToString(part)
                            ),
                            JsonObject.class
                    ).join();

                    index++;
                }
            }

            Message message = this.<Message>request(
                    "VOICE_UPLOAD_COMPLETE",
                    Map.of("uploadId", uploadId),
                    Message.class
            ).join();

            uploadId = null;

            return message;

        } catch (IOException exception) {
            throw new UncheckedIOException(exception);

        } finally {
            if (uploadId != null) {
                abortUpload(uploadId);
            }
        }
    }


    /** Best effort: the server also deletes partial uploads when the connection ends. */
    private void abortUpload(String uploadId) {
        try {
            request(
                    "VOICE_UPLOAD_ABORT",
                    Map.of("uploadId", uploadId),
                    JsonObject.class
            ).join();

        } catch (RuntimeException ignored) {
        }
    }

    /**
     * Downloads a voice message (192 KB chunks) into a per-run temporary cache and
     * returns the local file. The server checks that this user belongs to the conversation.
     * Several players asking for the same attachment share one download.
     */
    public CompletableFuture<Path> downloadVoice(long attachmentId) {

        if (attachmentId <= 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Invalid voice message.")
            );
        }

        CompletableFuture<Path> existing = voiceCache.get(attachmentId);

        if (existing != null) {
            if (!existing.isDone()
                    || (!existing.isCompletedExceptionally()
                    && Files.exists(existing.getNow(null)))) {

                return existing;
            }

            voiceCache.remove(attachmentId, existing);
        }

        CompletableFuture<Path> created = new CompletableFuture<>();
        CompletableFuture<Path> raced = voiceCache.putIfAbsent(attachmentId, created);

        if (raced != null) {
            return raced;
        }

        try {
            transferExecutor.execute(() -> {
                try {
                    created.complete(fetchVoiceFile(attachmentId));

                } catch (Throwable failure) {
                    voiceCache.remove(attachmentId, created);
                    created.completeExceptionally(failure);
                }
            });

        } catch (RejectedExecutionException exception) {
            voiceCache.remove(attachmentId, created);
            created.completeExceptionally(
                    new IOException("The connection is closed.", exception)
            );
        }

        return created;
    }


    private Path fetchVoiceFile(long attachmentId) throws IOException {

        Path dir = voiceCacheDirectory();
        Path part = dir.resolve("voice-" + attachmentId + ".part");
        Path target = dir.resolve("voice-" + attachmentId + ".wav");

        try {
            long offset = 0;

            try (OutputStream out = Files.newOutputStream(part)) {

                while (true) {

                    JsonObject chunk = this.<JsonObject>request(
                            "VOICE_DOWNLOAD_CHUNK",
                            Map.of(
                                    "attachmentId", attachmentId,
                                    "offset", offset,
                                    "length", VOICE_DOWNLOAD_CHUNK_BYTES
                            ),
                            JsonObject.class
                    ).join();

                    byte[] data = Base64.getDecoder()
                            .decode(chunk.get("data").getAsString());

                    long total = chunk.get("totalSize").getAsLong();
                    boolean eof = chunk.get("eof").getAsBoolean();

                    if (data.length == 0 && !eof) {
                        throw new IOException(
                                "The server sent an empty audio chunk."
                        );
                    }

                    out.write(data);
                    offset += data.length;

                    if (offset > VOICE_MAX_BYTES) {
                        throw new IOException(
                                "The voice message is too large."
                        );
                    }

                    if (eof || offset >= total) {
                        break;
                    }
                }
            }

            if (offset <= 44) {
                throw new IOException("The voice message is empty.");
            }

            Files.move(
                    part,
                    target,
                    StandardCopyOption.REPLACE_EXISTING
            );

            target.toFile().deleteOnExit();

            return target;

        } finally {
            Files.deleteIfExists(part);
        }
    }


    private Path voiceCacheDirectory() throws IOException {
        synchronized (cacheLock) {
            if (voiceCacheDir == null) {
                Path dir = Files.createTempDirectory("whatsapp-voice-cache-");
                dir.toFile().deleteOnExit();
                voiceCacheDir = dir;
            }

            return voiceCacheDir;
        }
    }

    private void cleanVoiceCache() {

        voiceCache.clear();

        Path dir;

        synchronized (cacheLock) {
            dir = voiceCacheDir;
            voiceCacheDir = null;
        }

        if (dir == null) return;

        try (var files = Files.list(dir)) {
            files.forEach(file -> {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                }
            });

        } catch (IOException ignored) {
        }

        try {
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
        }
    }
    public CompletableFuture<Message> sendAttachment(
            long conversationId,
            File file,
            FileType fileType
    ) {
        return CompletableFuture.supplyAsync(() -> {

            try {
                if (file == null || !file.isFile() || !file.canRead()) {
                    throw new IOException("Invalid file.");
                }

                if (fileType == null
                        || !Set.of(FileType.IMAGE, FileType.VIDEO, FileType.FILE)
                        .contains(fileType)) {
                    throw new IOException("Unsupported file type.");
                }

                long fileSize = Files.size(file.toPath());

                if (fileSize <= 0 || fileSize > 100L * 1024 * 1024) {
                    throw new IOException("Invalid file size.");
                }

                String mimeType = Files.probeContentType(file.toPath());

                if (mimeType == null) {
                    mimeType = "application/octet-stream";
                }

                String storedName;

                try (Socket socket = new Socket()) {
                    socket.connect(
                            new InetSocketAddress(host, mediaPort),
                            5000
                    );
                    socket.setSoTimeout(30_000);

                    try (DataOutputStream output =
                                 new DataOutputStream(socket.getOutputStream());
                         DataInputStream input =
                                 new DataInputStream(socket.getInputStream());
                         InputStream fileInput = Files.newInputStream(file.toPath())) {

                        output.writeUTF(file.getName());
                        output.writeUTF(fileType.name());
                        output.writeLong(fileSize);

                        fileInput.transferTo(output);
                        output.flush();

                        String status = input.readUTF();

                        if (!"SUCCESS".equals(status)) {
                            throw new IOException("Media upload failed.");
                        }

                        storedName = input.readUTF();
                    }
                }

                Map<String, Object> payload = Map.of(
                        "conversationId", conversationId,
                        "fileName", file.getName(),
                        "storedName", storedName,
                        "fileType", fileType.name(),
                        "mimeType", mimeType,
                        "fileSize", fileSize
                );

                return this.<Message>request(
                        "SEND_ATTACHMENT",
                        payload,
                        Message.class
                ).join();

            } catch (Exception exception) {
                throw new CompletionException(exception);
            }

        }, transferExecutor);
    }
    public CompletableFuture<Void> downloadAttachment(
            String storedName,
            File destination
    ) {
        return CompletableFuture.runAsync(() -> {

            try {
                if (storedName == null
                        || !storedName.matches("[a-fA-F0-9-]+\\.[a-zA-Z0-9]+")) {
                    throw new IOException("Invalid stored file name.");
                }

                if (destination == null) {
                    throw new IOException("Invalid destination.");
                }

                try (Socket socket = new Socket()) {

                    socket.connect(
                            new InetSocketAddress(host, mediaPort),
                            5000
                    );

                    socket.setSoTimeout(30_000);

                    try (DataOutputStream output =
                                 new DataOutputStream(socket.getOutputStream());
                         DataInputStream input =
                                 new DataInputStream(socket.getInputStream())) {

                        output.writeUTF("DOWNLOAD");
                        output.writeUTF(storedName);
                        output.flush();

                        String status = input.readUTF();

                        if (!"SUCCESS".equals(status)) {
                            throw new IOException("Download failed.");
                        }

                        long fileSize = input.readLong();

                        if (fileSize <= 0 || fileSize > 100L * 1024 * 1024) {
                            throw new IOException("Invalid file size.");
                        }

                        try (var fileOutput =
                                     Files.newOutputStream(destination.toPath())) {

                            byte[] buffer = new byte[8192];
                            long remaining = fileSize;

                            while (remaining > 0) {
                                int count = input.read(
                                        buffer,
                                        0,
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

            } catch (Exception exception) {
                throw new CompletionException(exception);
            }

        }, transferExecutor);
    }
    // =========================================================
    // AUDIO / VIDEO CALLS
    // =========================================================

    public CompletableFuture<JsonObject> startCall(
            long receiverId,
            String callType
    ) {
        return startCall(receiverId, callType, 0);
    }

    public CompletableFuture<JsonObject> startCall(long receiverId, String callType, long groupId) {
        if (receiverId <= 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Invalid receiver id.")
            );
        }

        String normalizedType = Objects.requireNonNull(callType)
                .trim()
                .toUpperCase(java.util.Locale.ROOT);

        if (!normalizedType.equals("AUDIO")
                && !normalizedType.equals("VIDEO")) {

            return CompletableFuture.failedFuture(
                    new IllegalArgumentException(
                            "Call type must be AUDIO or VIDEO."
                    )
            );
        }

        return request(
                "START_CALL",
                Map.of(
                        "receiverId", receiverId,
                        "groupId", groupId,
                        "callType", normalizedType
                ),
                JsonObject.class
        );
    }

    public CompletableFuture<JsonObject> startGroupCall(
            long groupId,
            String callType
    ) {
        if (groupId <= 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Invalid group id.")
            );
        }

        String normalizedType;

        try {
            normalizedType = Objects.requireNonNull(callType)
                    .trim()
                    .toUpperCase(java.util.Locale.ROOT);
        } catch (NullPointerException e) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Call type is required.")
            );
        }

        if (!normalizedType.equals("AUDIO")
                && !normalizedType.equals("VIDEO")) {

            return CompletableFuture.failedFuture(
                    new IllegalArgumentException(
                            "Call type must be AUDIO or VIDEO."
                    )
            );
        }

        return request(
                "START_CALL",
                Map.of(
                        "receiverId", 0,
                        "groupId", groupId,
                        "callType", normalizedType
                ),
                JsonObject.class
        );
    }

    public CompletableFuture<JsonObject> acceptCall(String callId) {
        return request(
                "ACCEPT_CALL",
                Map.of("callId", Objects.requireNonNull(callId)),
                JsonObject.class
        );
    }

    public CompletableFuture<JsonObject> rejectCall(String callId) {
        return request(
                "REJECT_CALL",
                Map.of("callId", Objects.requireNonNull(callId)),
                JsonObject.class
        );
    }

    public CompletableFuture<JsonObject> endCall(String callId) {
        return request(
                "END_CALL",
                Map.of("callId", Objects.requireNonNull(callId)),
                JsonObject.class
        );
    }

    public CompletableFuture<JsonObject> sendRtcSignal(
            String callId,
            long targetUserId,
            String signalType,
            JsonElement signalData
    ) {
        Objects.requireNonNull(callId);
        Objects.requireNonNull(signalType);
        Objects.requireNonNull(signalData);

        if (targetUserId <= 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Invalid target user id.")
            );
        }

        return request(
                "RTC_SIGNAL",
                Map.of(
                        "callId", callId,
                        "targetUserId", targetUserId,
                        "signalType", signalType,
                        "signalData", signalData
                ),
                JsonObject.class
        );
    }

    // =========================================================
    // EVENT LISTENERS
    // =========================================================

    public void addMessageListener(Consumer<Message> listener) {
        messageListeners.add(Objects.requireNonNull(listener));
    }

    public void removeMessageListener(Consumer<Message> listener) {
        messageListeners.remove(listener);
    }

    public void addEventListener(Consumer<Envelope> listener) {
        eventListeners.add(Objects.requireNonNull(listener));
    }

    public void removeEventListener(Consumer<Envelope> listener) {
        eventListeners.remove(listener);
    }

    public void addDisconnectListener(Consumer<String> listener) {
        disconnectListeners.add(Objects.requireNonNull(listener));
    }

    public void removeDisconnectListener(Consumer<String> listener) {
        disconnectListeners.remove(listener);
    }

    public boolean isConnected() {
        return connected && !closed;
    }

    // =========================================================
    // DISCONNECTION
    // =========================================================

    private void disconnect(
            long session,
            String reason,
            Throwable cause,
            boolean permanent
    ) {
        List<CompletableFuture<Envelope>> requests;
        CompletableFuture<Void> attempt;

        synchronized (lifecycleLock) {

            if (closed || (!permanent && generation != session)) {
                return;
            }

            ++generation;
            closed = permanent;
            connected = false;
            authenticatedId = 0;

            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }

            socket = null;
            output = null;

            attempt = connecting;
            connecting = null;

            requests = List.copyOf(pending.values());
            pending.clear();
        }

        if (attempt != null) {
            attempt.completeExceptionally(cause);
        }

        requests.forEach(
                future -> future.completeExceptionally(cause)
        );

        if (permanent) {
            writerExecutor.shutdownNow();
        }

        for (Consumer<String> listener : disconnectListeners) {
            try {
                listener.accept(reason);
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void close() {
        disconnect(
                generation,
                "Connection closed.",
                new IOException("The connection was closed."),
                true
        );

        // SCRUM-20
        transferExecutor.shutdownNow();
        cleanVoiceCache();
    }
}
