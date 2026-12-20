
package com.whatsapp.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.whatsapp.dao.UserDAO;
import com.whatsapp.media.WebRtcSignaling;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.protocol.Protocol.Envelope;
import com.whatsapp.repository.ChatRepository;
import com.whatsapp.repository.ConversationRepository;
import com.whatsapp.repository.MessageRepository;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class ClientHandler implements Runnable, AutoCloseable {

    private final Socket socket;
    private final ClientManager clientManager;
    private final ChatRepository repository;
    private final CallManager callManager;
    private final WebRtcSignaling webRtcSignaling;
    private final UserDAO userDAO;

    private final MessageRepository messageRepository = new MessageRepository();
    private final ConversationRepository conversationRepository = new ConversationRepository();

    private final UUID clientId = UUID.randomUUID();
    private final Object writeLock = new Object();
    private final CountDownLatch finished = new CountDownLatch(1);

    private BufferedWriter output;
    private volatile Long userId;
    private User authenticatedUser;

    /**
     * Compatibility constructor for socket-level tests and older callers.
     */
    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository
    ) {
        this(socket, clientManager, repository, new CallManager(), null);
    }

    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            CallManager callManager,
            WebRtcSignaling webRtcSignaling
    ) {
        this.socket = socket;
        this.clientManager = clientManager;
        this.repository = repository;
        this.callManager = callManager;

        this.webRtcSignaling = webRtcSignaling != null
                ? webRtcSignaling
                : new WebRtcSignaling(callManager, clientManager);
    public ClientHandler(Socket socket, ClientManager clientManager,
                         ChatRepository repository) {
        this(socket, clientManager, repository, new UserDAO());
    }

    public ClientHandler(Socket socket, ClientManager clientManager,
                         ChatRepository repository, UserDAO userDAO) {
        this.socket = socket;
        this.clientManager = clientManager;
        this.repository = repository;
        this.userDAO = userDAO;
    }

    public UUID getClientId() {
        return clientId;
    }

    public Long getUserId() {
        return userId;
    }

    void setUserId(Long userId) {
        this.userId = userId;
    }

    @Override
    public void run() {
        try (BufferedReader input = new BufferedReader(
                new InputStreamReader(
                        socket.getInputStream(),
                        StandardCharsets.UTF_8
                )
        )) {
            synchronized (writeLock) {
                output = new BufferedWriter(
                        new OutputStreamWriter(
                                socket.getOutputStream(),
                                StandardCharsets.UTF_8
                        )
                );
            }

            // Retain the diagnostic protocol used by SocketClientTest.
            sendMessage("CONNECTED|" + clientId);

            String frame;

            while ((frame = Protocol.readFrame(
                    input,
                    Protocol.MAX_REQUEST_LENGTH
            )) != null) {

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

            Long disconnectedUserId = userId;

            if (disconnectedUserId != null
                    && !clientManager.hasOtherSession(this, disconnectedUserId)) {

                List<CallRoom> affectedCalls =
                        callManager.getCallsForUser(disconnectedUserId);

                callManager.removeUserFromAllCalls(disconnectedUserId);

                for (CallRoom room : affectedCalls) {

                    String eventType =
                            room.getStatus() == CallRoom.CallStatus.ENDED
                                    ? "CALL_ENDED"
                                    : "CALL_PARTICIPANT_LEFT";

                    Map<String, Object> eventPayload = Map.of(
                            "callId", room.getCallId(),
                            "userId", disconnectedUserId
                    );

                    notifyParticipants(
                            room,
                            eventType,
                            eventPayload,
                            disconnectedUserId
                    );
                }
            }

            close();

            try {
                clientManager.removeClient(this, repository);
            } finally {
                finished.countDown();
            }
        }
    }

    // Authentification JSON
    private User login(JsonObject payload) {

        if (authenticatedUser != null) {
            throw new IllegalStateException(
                    "This connection is already authenticated.");
        }

        String identifier = requiredString(payload, "identifier");
        String password = requiredString(payload, "password");

        if (identifier.matches(".*\\d.*")
                && !identifier.matches("\\d{10}")) {
            throw new IllegalArgumentException(
                    "Le numéro de téléphone doit contenir exactement 10 chiffres.");
        }

        User user = userDAO.authenticateByIdentifier(identifier, password);

        if (user == null) {
            throw new IllegalArgumentException(
                    "Wrong phone number, username, or password.");
        }

        authenticatedUser = user;
        userId = user.getId();

        userDAO.updateUserStatus(user.getId(), true);

        System.out.println("Authenticated user: " + user.getUsername());

        return sanitize(user);
    }

    // Inscription sans authentification automatique
    private User register(JsonObject payload) {

        if (authenticatedUser != null) {
            throw new IllegalStateException(
                    "This connection is already authenticated.");
        }

        String fullName = requiredString(payload, "fullName");
        String username = requiredString(payload, "username");
        String phoneNumber = requiredString(payload, "phoneNumber");
        String password = requiredString(payload, "password");

        if (!phoneNumber.matches("\\d{10}")) {
            throw new IllegalArgumentException(
                    "Le numéro de téléphone doit contenir exactement 10 chiffres.");
        }

        if (password.length() < 8) {
            throw new IllegalArgumentException(
                    "The password must contain at least 8 characters.");
        }

        if (userDAO.findByPhoneNumber(phoneNumber) != null) {
            throw new IllegalArgumentException(
                    "That phone number is already registered.");
        }

        if (userDAO.findByUsername(username) != null) {
            throw new IllegalArgumentException(
                    "That username is already taken.");
        }

        User user = new User(username, fullName, phoneNumber, password);

        if (!userDAO.addUser(user)) {
            throw new IllegalArgumentException(
                    "The account could not be created.");
        }

        User registered = userDAO.findByPhoneNumber(phoneNumber);

        if (registered == null) {
            throw new IllegalStateException(
                    "The account was created but could not be retrieved.");
        }

        userDAO.updateUserStatus(registered.getId(), false);

        System.out.println("Registered user: " + registered.getUsername());

        return sanitize(registered);
    }

    // Déconnexion
    private Void logout() {

        User user = authenticatedUser;

        if (user != null) {
            userDAO.updateUserStatus(user.getId(), false);

            authenticatedUser = null;
            userId = null;
        }

        return null;
    }

    // Mise à jour du profil
    private User updateProfile(JsonObject payload) {

        if (authenticatedUser == null) {
            throw new IllegalStateException(
                    "You must be logged in to update your profile.");
        }

        String username = requiredString(payload, "username");
        String fullName = requiredString(payload, "fullName");
        String phoneNumber = requiredString(payload, "phoneNumber");

        if (!phoneNumber.matches("\\d{10}")) {
            throw new IllegalArgumentException(
                    "Le numéro de téléphone doit contenir exactement 10 chiffres.");
        }

        User updatedUser = new User();

        // L'identifiant vient de la session authentifiée,
        // jamais du client.
        updatedUser.setId(authenticatedUser.getId());

        updatedUser.setUsername(username);
        updatedUser.setFullName(fullName);
        updatedUser.setPhoneNumber(phoneNumber);

        // Conserver la photo de profil actuelle.
        updatedUser.setProfilePicture(
                authenticatedUser.getProfilePicture());

        if (!userDAO.updateUser(updatedUser)) {
            throw new IllegalArgumentException(
                    "Profile update failed. Username or phone number may already exist.");
        }

        // Actualiser les informations de la session.
        authenticatedUser.setUsername(username);
        authenticatedUser.setFullName(fullName);
        authenticatedUser.setPhoneNumber(phoneNumber);

        System.out.println("Profile updated: " + username);

        return sanitize(authenticatedUser);
    }

    // Ne jamais renvoyer le mot de passe au client
    private static User sanitize(User user) {
        user.setPassword(null);
        return user;
    }

    /**
     * JSON login: accepts either the 10-digit phone number or username.
     */
    private User login(JsonObject payload) throws SQLException {

        if (authenticatedUser != null) {
            throw new IllegalStateException(
                    "This connection is already authenticated."
            );
        }

        String identifier = requiredString(payload, "identifier").trim();
        String password = requiredString(payload, "password");

        // If the identifier contains digits, it must be a 10-digit phone number.
        if (identifier.matches(".*\\d.*")
                && !identifier.matches("\\d{10}")) {
            throw new IllegalArgumentException(
                    "Le numéro de téléphone doit contenir exactement 10 chiffres."
            );
        }

        User user = userDAO.authenticateByIdentifier(identifier, password);

        if (user == null) {
            throw new IllegalArgumentException(
                    "Username/phone number or password is incorrect."
            );
        }

        // Keep ClientManager registration: presence, messages and call signaling rely on it.
        clientManager.selectUser(this, user.getId(), repository);
        authenticatedUser = user;

        System.out.println("Authenticated user: " + user.getUsername());
        return sanitize(user);
    }

    /**
     * JSON registration. New accounts are not logged in automatically.
     */
    private User register(JsonObject payload) {

        if (authenticatedUser != null || userId != null) {
            throw new IllegalStateException(
                    "Log out before creating another account on this connection."
            );
        }

        String fullName = requiredString(payload, "fullName").trim();
        String username = requiredString(payload, "username").trim();
        String phoneNumber = requiredString(payload, "phoneNumber").trim();
        String password = requiredString(payload, "password");

        if (fullName.length() < 2 || fullName.length() > 100) {
            throw new IllegalArgumentException(
                    "Full name must contain 2 to 100 characters."
            );
        }

        if (!username.matches("[A-Za-z0-9_]{3,50}")) {
            throw new IllegalArgumentException(
                    "Username must contain 3 to 50 letters, numbers, or underscores."
            );
        }

        if (!phoneNumber.matches("\\d{10}")) {
            throw new IllegalArgumentException(
                    "Phone number must contain exactly 10 digits."
            );
        }

        if (password.length() < 8 || password.length() > 72) {
            throw new IllegalArgumentException(
                    "Password must contain 8 to 72 characters."
            );
        }

        if (userDAO.findByPhoneNumber(phoneNumber) != null) {
            throw new IllegalArgumentException(
                    "This phone number is already registered."
            );
        }

        if (userDAO.findByUsername(username) != null) {
            throw new IllegalArgumentException(
                    "This username is already taken."
            );
        }

        User newUser = new User(
                username,
                fullName,
                phoneNumber,
                password
        );

        if (!userDAO.addUser(newUser)) {
            throw new IllegalStateException(
                    "The account could not be created. Check the database and account details."
            );
        }

        User created = userDAO.findByPhoneNumber(phoneNumber);

        if (created == null) {
            throw new IllegalStateException(
                    "The account was created but could not be loaded."
            );
        }

        // Registration does not automatically authenticate the new account.
        userDAO.updateUserStatus(created.getId(), false);

        System.out.println("Registered user: " + created.getUsername());

        return sanitize(created);
    }

    /**
     * Log out but keep the TCP connection available for a later login.
     */
    private Map<String, Object> logout() {

        Long loggedUserId = userId;

        if (loggedUserId == null) {
            throw new IllegalStateException(
                    "No authenticated user is connected."
            );
        }

        List<CallRoom> affectedCalls =
                callManager.getCallsForUser(loggedUserId);

        callManager.removeUserFromAllCalls(loggedUserId);

        for (CallRoom room : affectedCalls) {

            String eventType =
                    room.getStatus() == CallRoom.CallStatus.ENDED
                            ? "CALL_ENDED"
                            : "CALL_PARTICIPANT_LEFT";

            notifyParticipants(
                    room,
                    eventType,
                    Map.of(
                            "callId", room.getCallId(),
                            "userId", loggedUserId
                    ),
                    loggedUserId
            );
        }

        authenticatedUser = null;

        clientManager.clearUser(this, repository);

        return Map.of("loggedOut", true);
    }

    /**
     * Never serialize a password hash to the client.
     */
    private static User sanitize(User user) {
        user.setPassword(null);
        return user;
    }

    // Legacy login protocol used by older clients.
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

        if (!phone.matches("\\d{10}")) {
            sendMessage("LOGIN_FAILED");
            return;
        }

        try {
            String password = new String(
                    Base64.getDecoder().decode(parts[2]),
                    StandardCharsets.UTF_8
            );

            User user = userDAO.authenticate(phone, password);

            if (user != null) {

                clientManager.selectUser(this, user.getId(), repository);

                authenticatedUser = user;

                sendMessage("LOGIN_SUCCESS");

                System.out.println(
                        "Authenticated user: " + user.getUsername()
                );

            } else {
                sendMessage("LOGIN_FAILED");
            }

        } catch (IllegalArgumentException | SQLException e) {
            sendMessage("LOGIN_FAILED");
        }
    }

    private void handle(String frame) {

        Envelope request;

        try {
            request = Protocol.JSON.fromJson(frame, Envelope.class);

            if (request == null
                    || request.requestId() == null
                    || request.requestId().length() > 100
                    || request.type() == null) {

                close();
                return;
            }

        } catch (JsonParseException | IllegalStateException exception) {
            close();
            return;
        }

        try {

            JsonObject payload =
                    request.payload() != null && request.payload().isJsonObject()
                            ? request.payload().getAsJsonObject()
                            : new JsonObject();

            Object result = switch (request.type()) {

                case "LOGIN" -> login(payload);

                case "REGISTER" -> register(payload);

                case "LOGOUT" -> logout();

                case "UPDATE_PROFILE" -> updateProfile(payload);

                case "LIST_USERS" -> repository.listUsers();

                case "SELECT_USER" ->
                        selectUser(requiredLong(payload, "userId"));

                case "LIST_CONTACTS" ->
                        repository.listContacts(requireUser());

                case "ADD_CONTACT" ->
                        repository.addContact(
                                requireUser(),
                                requiredString(payload, "identity")
                        );

                case "LIST_CONVERSATIONS" ->
                        repository.listConversations(requireUser());

                case "OPEN_CONVERSATION" ->
                        repository.openDirectConversation(
                                requireUser(),
                                requiredLong(payload, "contactUserId")
                        );

                case "LIST_MESSAGES" ->
                        repository.listMessages(
                                requireUser(),
                                requiredLong(payload, "conversationId")
                        );

                case "SEND_MESSAGE" ->
                        sendChatMessage(
                                requireUser(),
                                requiredLong(payload, "conversationId"),
                                requiredString(payload, "content")
                        );

                case "MARK_READ" ->
                        Map.of(
                                "updated",
                                messageRepository.markAsRead(
                                        requireUser(),
                                        requiredLong(payload, "conversationId")
                                )
                        );

                case "DELETE_MESSAGE" -> {
                    messageRepository.deleteMessage(
                            requireUser(),
                            requiredLong(payload, "messageId")
                    );

                    yield Map.of("deleted", true);
                }

                case "LIST_PARTICIPANTS" ->
                        conversationRepository.getParticipants(
                                requireUser(),
                                requiredLong(payload, "conversationId")
                        );

                case "START_CALL" ->
                        startCall(
                                requireUser(),
                                requiredLong(payload, "receiverId"),
                                parseCallType(requiredString(payload, "callType"))
                        );

                case "ACCEPT_CALL" ->
                        acceptCall(
                                requireUser(),
                                requiredString(payload, "callId")
                        );

                case "REJECT_CALL" ->
                        rejectCall(
                                requireUser(),
                                requiredString(payload, "callId")
                        );

                case "END_CALL" ->
                        endCall(
                                requireUser(),
                                requiredString(payload, "callId")
                        );

                case "RTC_SIGNAL" ->
                        relayRtcSignal(requireUser(), payload);

                default ->
                        throw new IllegalArgumentException("Unknown command.");
            };

            sendMessage(
                    Protocol.JSON.toJson(
                            Envelope.response(request, result)
                    )
            );

        } catch (IllegalArgumentException | IllegalStateException exception) {

            sendMessage(
                    Protocol.JSON.toJson(
                            Envelope.failure(request, exception.getMessage())
                    )
            );

        } catch (SQLException exception) {

            sendMessage(
                    Protocol.JSON.toJson(
                            Envelope.failure(
                                    request,
                                    "The database operation failed. Check the database connection and try again."
                            )
                    )
            );

            // Detailed SQL diagnostics.
            System.err.println("========== DATABASE ERROR ==========");
            System.err.println("SQL State: " + exception.getSQLState());
            System.err.println("Error Code: " + exception.getErrorCode());
            System.err.println("Message: " + exception.getMessage());

            exception.printStackTrace();

            System.err.println("====================================");

        } catch (RuntimeException exception) {

            sendMessage(
                    Protocol.JSON.toJson(
                            Envelope.failure(
                                    request,
                                    "The request could not be processed."
                            )
                    )
            );
        }
    }

    private User selectUser(long selectedId) throws SQLException {

        if (authenticatedUser != null
                && authenticatedUser.getId() != selectedId) {

            throw new IllegalStateException(
                    "An authenticated session cannot switch to another user."
            );
        }

        User user = repository.findUser(selectedId);

        if (user == null) {
            throw new IllegalArgumentException(
                    "That user no longer exists."
            );
        }

        clientManager.selectUser(this, selectedId, repository);

        user.setOnline(true);

        return user;
    }

    private Message sendChatMessage(
            long senderId,
            long conversationId,
            String content
    ) throws SQLException {

        Set<Long> members = repository.memberIds(conversationId);

        Message message = repository.sendMessage(
                senderId,
                conversationId,
                content
        );

        clientManager.publishMessage(message, members);

        return message;
    }

    private Map<String, Object> startCall(
            long callerId,
            long receiverId,
            CallRoom.CallType callType
    ) {

        if (!clientManager.isOnline(receiverId)) {
            throw new IllegalStateException("The user is offline.");
        }

        if (callManager.isUserBusy(callerId)) {
            throw new IllegalStateException("You are already in a call.");
        }

        if (callManager.isUserBusy(receiverId)) {
            throw new IllegalStateException("The user is already in a call.");
        }

        CallRoom room = callManager.createCall(
                callerId,
                receiverId,
                callType
        );

        Map<String, Object> invitation = Map.of(
                "callId", room.getCallId(),
                "callerId", callerId,
                "callType", room.getCallType().name(),
                "status", room.getStatus().name()
        );

        if (!clientManager.sendToUser(
                receiverId,
                Envelope.event("INCOMING_CALL", invitation)
        )) {

            callManager.endCall(room.getCallId(), callerId);

            throw new IllegalStateException(
                    "The user went offline. Try again."
            );
        }

        return Map.of(
                "callId", room.getCallId(),
                "callType", room.getCallType().name(),
                "status", room.getStatus().name()
        );
    }

    private Map<String, Object> acceptCall(
            long userId,
            String callId
    ) {

        CallRoom room = callManager.acceptCall(callId, userId);

        Map<String, Object> payload = Map.of(
                "callId", callId,
                "userId", userId
        );

        notifyParticipants(
                room,
                "CALL_ACCEPTED",
                payload,
                userId
        );

        return Map.of(
                "callId", callId,
                "status", room.getStatus().name()
        );
    }

    private Map<String, Object> rejectCall(
            long userId,
            String callId
    ) {

        CallRoom room = callManager.rejectCall(callId, userId);

        Map<String, Object> payload = Map.of(
                "callId", callId,
                "userId", userId,
                "status", room.getStatus().name()
        );

        notifyParticipants(
                room,
                "CALL_REJECTED",
                payload,
                userId
        );

        return Map.of(
                "callId", callId,
                "status", room.getStatus().name()
        );
    }

    private Map<String, Object> endCall(
            long userId,
            String callId
    ) {

        CallRoom room = callManager.getCall(callId);

        if (room == null) {
            throw new IllegalArgumentException("Call not found.");
        }

        boolean groupCall = room.getGroupId() != null;

        callManager.endCall(callId, userId);

        String eventType =
                groupCall && userId != room.getCreatorId()
                        ? "CALL_PARTICIPANT_LEFT"
                        : "CALL_ENDED";

        notifyParticipants(
                room,
                eventType,
                Map.of(
                        "callId", callId,
                        "userId", userId
                ),
                userId
        );

        return Map.of(
                "callId", callId,
                "status", room.getStatus().name()
        );
    }

    private Map<String, Object> relayRtcSignal(
            long senderId,
            JsonObject payload
    ) {

        String callId = requiredString(payload, "callId");

        long targetUserId = requiredLong(payload, "targetUserId");

        String signalType = requiredString(payload, "signalType")
                .toUpperCase(Locale.ROOT);

        JsonElement signalData = payload.get("signalData");

        webRtcSignaling.relaySignal(
                senderId,
                targetUserId,
                callId,
                signalType,
                signalData
        );

        return Map.of(
                "sent", true,
                "callId", callId
        );
    }

    private static CallRoom.CallType parseCallType(String value) {

        try {
            return CallRoom.CallType.valueOf(
                    value.trim().toUpperCase(Locale.ROOT)
            );

        } catch (RuntimeException exception) {
            throw new IllegalArgumentException(
                    "callType must be AUDIO or VIDEO."
            );
        }
    }

    private void notifyParticipants(
            CallRoom room,
            String eventType,
            Map<String, Object> payload,
            long excludedUserId
    ) {

        Envelope event = Envelope.event(eventType, payload);

        for (Long participantId : room.getParticipants()) {

            if (participantId != excludedUserId) {
                clientManager.sendToUser(participantId, event);
            }
        }
    }

    private long requireUser() {

        if (userId == null) {
            throw new IllegalStateException(
                    "Select an existing user first."
            );
        }

        return userId;
    }

    private static long requiredLong(
            JsonObject payload,
            String name
    ) {

        try {
            long value = payload.get(name).getAsLong();

            if (value <= 0) {
                throw new IllegalArgumentException();
            }

            return value;

        } catch (RuntimeException exception) {
            throw new IllegalArgumentException(
                    "A valid " + name + " is required."
            );
        }
    }

    private static String requiredString(
            JsonObject payload,
            String name
    ) {

        if (!payload.has(name)
                || !payload.get(name).isJsonPrimitive()
                || !payload.getAsJsonPrimitive(name).isString()) {

            throw new IllegalArgumentException(
                    name + " is required."
            );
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

            } catch (IOException exception) {
                close();
            }
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    void awaitFinished(long timeoutNanos) throws InterruptedException {
        finished.await(
                Math.max(0, timeoutNanos),
                TimeUnit.NANOSECONDS
        );
    }
}
