package com.whatsapp.server;

import com.whatsapp.repository.ConversationRepository;
import com.whatsapp.repository.MessageRepository;
import java.util.Map;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.whatsapp.dao.UserDAO;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.protocol.Protocol.Envelope;
import com.whatsapp.repository.ChatRepository;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class ClientHandler implements Runnable, AutoCloseable {
    private final Socket socket;
    private final ClientManager clientManager;
    private final ChatRepository repository;
    private final MessageRepository messageRepository = new MessageRepository();
    private final ConversationRepository conversationRepository = new ConversationRepository();

    private final UUID clientId = UUID.randomUUID();
    private final Object writeLock = new Object();
    private final CountDownLatch finished = new CountDownLatch(1);
    private final UserDAO userDAO = new UserDAO();
    private BufferedWriter output;
    private volatile Long userId;
    private User authenticatedUser;

    public ClientHandler(Socket socket, ClientManager clientManager, ChatRepository repository) {
        this.socket = socket;
        this.clientManager = clientManager;
        this.repository = repository;
    }

    public UUID getClientId() { return clientId; }
    public Long getUserId() { return userId; }
    void setUserId(long userId) { this.userId = userId; }

    @Override
    public void run() {
        try (BufferedReader input = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
            synchronized (writeLock) {
                output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            }
            // Retain the diagnostic protocol used by SocketClientTest.
            sendMessage("CONNECTED|" + clientId);
            String frame;
            while ((frame = Protocol.readFrame(input, Protocol.MAX_REQUEST_LENGTH)) != null) {
                String[] parts = frame.split("\\|", 3);
                String command = parts[0];
                if ("PING".equalsIgnoreCase(command)) {
                    sendMessage("PONG");
                } else if ("QUIT".equalsIgnoreCase(command)) {
                    sendMessage("BYE");
                    break;
                } else if ("LOGIN".equalsIgnoreCase(command)) {
                    handleLogin(parts);
                } else {
                    handle(frame);
                }
            }
        } catch (IOException ignored) {
            // EOF, shutdown, and oversized frames all end this session.
        } finally {
            // Mettre l'utilisateur hors ligne
            if (authenticatedUser != null) {
                userDAO.updateUserStatus(authenticatedUser.getId(), false);
            }
            close();
            try { clientManager.removeClient(this, repository); }
            finally { finished.countDown(); }
        }
    }

    // Traiter la demande d'authentification
    private void handleLogin(String[] parts) {
        if (parts.length != 3) {
            sendMessage("LOGIN_FAILED");
            return;
        }

        if (authenticatedUser != null) {
            sendMessage("ALREADY_AUTHENTICATED");
            return;
        }

        String phone = parts[1];

        try {
            String password = new String(
                    Base64.getDecoder().decode(parts[2]),
                    StandardCharsets.UTF_8
            );

            User user = userDAO.authenticate(phone, password);

            if (user != null) {
                authenticatedUser = user;
                userId = user.getId();

                userDAO.updateUserStatus(user.getId(), true);

                sendMessage("LOGIN_SUCCESS");

                System.out.println(
                        "Authenticated user: " + user.getUsername()
                );
            } else {
                sendMessage("LOGIN_FAILED");
            }
        } catch (IllegalArgumentException e) {
            sendMessage("LOGIN_FAILED");
        }
    }

    private void handle(String frame) {
        Envelope request;
        try {
            request = Protocol.JSON.fromJson(frame, Envelope.class);
            if (request == null || request.requestId() == null || request.requestId().length() > 100
                    || request.type() == null) {
                close();
                return;
            }
        } catch (JsonParseException | IllegalStateException exception) {
            close();
            return;
        }

        try {
            JsonObject payload = request.payload() != null && request.payload().isJsonObject()
                    ? request.payload().getAsJsonObject() : new JsonObject();
            Object result = switch (request.type()) {
                case "LIST_USERS" -> repository.listUsers();
                // Temporary local integration only; the authentication module will replace this selection.
                case "SELECT_USER" -> selectUser(requiredLong(payload, "userId"));
                case "LIST_CONTACTS" -> repository.listContacts(requireUser());
                case "ADD_CONTACT" -> repository.addContact(requireUser(), requiredString(payload, "identity"));
                case "LIST_CONVERSATIONS" -> repository.listConversations(requireUser());
                case "OPEN_CONVERSATION" -> repository.openDirectConversation(requireUser(), requiredLong(payload, "contactUserId"));
                case "LIST_MESSAGES" -> repository.listMessages(requireUser(), requiredLong(payload, "conversationId"));
                case "SEND_MESSAGE" -> sendChatMessage(requireUser(), requiredLong(payload, "conversationId"), requiredString(payload, "content"));
                case "MARK_READ" -> Map.of("updated", messageRepository.markAsRead(requireUser(), requiredLong(payload, "conversationId")));
                case "DELETE_MESSAGE" -> {
                    messageRepository.deleteMessage(requireUser(), requiredLong(payload, "messageId"));
                    yield Map.of("deleted", true);
                }
                case "LIST_PARTICIPANTS" -> conversationRepository.getParticipants(requireUser(), requiredLong(payload, "conversationId"));
                default -> throw new IllegalArgumentException("Unknown command.");
            };
            sendMessage(Protocol.JSON.toJson(Envelope.response(request, result)));
        } catch (IllegalArgumentException | IllegalStateException exception) {
            sendMessage(Protocol.JSON.toJson(Envelope.failure(request, exception.getMessage())));
        } catch (SQLException exception) {
            sendMessage(Protocol.JSON.toJson(Envelope.failure(request,
                    "The database operation failed. Check the database connection and try again.")));
            System.err.println("Database request failed (SQL state " + exception.getSQLState() + ").");
        } catch (RuntimeException exception) {
            sendMessage(Protocol.JSON.toJson(Envelope.failure(request, "The request could not be processed.")));
        }
    }

    private User selectUser(long selectedId) throws SQLException {
        User user = repository.findUser(selectedId);
        if (user == null) { throw new IllegalArgumentException("That user no longer exists."); }
        clientManager.selectUser(this, selectedId, repository);
        user.setOnline(true);
        return user;
    }

    private Message sendChatMessage(long senderId, long conversationId, String content) throws SQLException {
        Set<Long> members = repository.memberIds(conversationId);
        Message message = repository.sendMessage(senderId, conversationId, content);
        clientManager.publishMessage(message, members);
        return message;
    }

    private long requireUser() {
        if (userId == null) { throw new IllegalStateException("Select an existing user first."); }
        return userId;
    }

    private static long requiredLong(JsonObject payload, String name) {
        try {
            long value = payload.get(name).getAsLong();
            if (value <= 0) { throw new IllegalArgumentException(); }
            return value;
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("A valid " + name + " is required.");
        }
    }

    private static String requiredString(JsonObject payload, String name) {
        if (!payload.has(name) || !payload.get(name).isJsonPrimitive()
                || !payload.getAsJsonPrimitive(name).isString()) {
            throw new IllegalArgumentException(name + " is required.");
        }
        return payload.get(name).getAsString();
    }

    public void sendMessage(String frame) {
        synchronized (writeLock) {
            try {
                if (output != null && !socket.isClosed()) {
                    output.write(frame);
                    output.newLine();
                    output.flush();
                }
            } catch (IOException exception) { close(); }
        }
    }

    @Override
    public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }

    void awaitFinished(long timeoutNanos) throws InterruptedException {
        finished.await(Math.max(0, timeoutNanos), TimeUnit.NANOSECONDS);
    }
}
