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
import com.whatsapp.model.MessageStatus;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.nio.file.Path;
import com.whatsapp.model.FileType;
import java.nio.file.Files;
public class ClientHandler implements Runnable, AutoCloseable {

    /** SCRUM-20: empêche une connexion de remplir le disque avec des uploads partiels parallèles. */
    private static final int MAX_PARALLEL_UPLOADS = 2;

    private final Socket socket;
    private final ClientManager clientManager;
    private final ChatRepository repository;
    private final CallManager callManager;
    private final WebRtcSignaling webRtcSignaling;
    private final UserDAO userDAO;

    private final MessageRepository messageRepository = new MessageRepository();
    private final ConversationRepository conversationRepository = new ConversationRepository();

    // --- SCRUM-20: messages vocaux ---
    private final VoiceRepository voiceRepository = new VoiceRepository();
    private final VoiceStorageService voiceStorage = new VoiceStorageService();

    /**
     * Uploads en cours pour CETTE connexion. Seul le thread du handler y touche
     * (les frames sont traitées une par une), donc aucun verrou n'est nécessaire.
     */
    private final Map<String, VoiceUploadSession> uploads = new HashMap<>();

    private final UUID clientId = UUID.randomUUID();
    private final Object writeLock = new Object();
    private final CountDownLatch finished = new CountDownLatch(1);

    private BufferedWriter output;
    private volatile Long userId;
    private User authenticatedUser;
    private final Path mediaStorageDirectory;
    private volatile long viewingConversationId;
    public long getViewingConversationId() { return viewingConversationId; }

    /**
     * Compatibility constructor for socket-level tests and older callers.
     */
    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository
    ) {
        this(socket, clientManager, repository, new UserDAO(), new CallManager(), null);
    }

    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            UserDAO userDAO
    ) {
        this(socket, clientManager, repository, userDAO, new CallManager(), null);
    }

    public ClientHandler(Socket socket, ClientManager clientManager, ChatRepository repository, UserDAO userDAO) {
        this(socket, clientManager, repository, userDAO, Path.of("uploads"));
    }

    public ClientHandler(Socket socket, ClientManager clientManager, ChatRepository repository,
                         UserDAO userDAO, Path mediaStorageDirectory) {
        this.socket = socket;
        this.clientManager = clientManager;
        this.repository = repository;
        this.userDAO = userDAO;
        this.mediaStorageDirectory = mediaStorageDirectory.toAbsolutePath().normalize();
    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            CallManager callManager,
            WebRtcSignaling webRtcSignaling
    ) {
        this(socket, clientManager, repository, new UserDAO(), callManager, webRtcSignaling);
    }

    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            UserDAO userDAO,
            CallManager callManager,
            WebRtcSignaling webRtcSignaling
    ) {
        this.socket = socket;
        this.clientManager = clientManager;
        this.repository = repository;
        this.userDAO = userDAO != null ? userDAO : new UserDAO();
        this.callManager = callManager != null ? callManager : new CallManager();
        this.webRtcSignaling = webRtcSignaling != null
                ? webRtcSignaling
                : new WebRtcSignaling(this.callManager, clientManager);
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

            // SCRUM-20: supprime les uploads vocaux partiels d'une connexion coupée.
            abortAllUploads();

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

    // Mise à jour du profil
    private User updateProfile(JsonObject payload) {

        if (authenticatedUser == null) {
            throw new IllegalStateException(
                    "You must be logged in to update your profile.");
        }

        String username = requiredString(payload, "username");
        String fullName = requiredString(payload, "fullName");
        String phoneNumber = requiredString(payload, "phoneNumber");

        if (!PhoneValidator.isValid(phoneNumber)) {
            throw new IllegalArgumentException(PhoneValidator.PHONE_ERROR_MESSAGE);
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

    /**
     * JSON login: accepts either a phone number (8–15 digits, optional +) or username.
     */
    private User login(JsonObject payload) throws SQLException {

        if (authenticatedUser != null) {
            throw new IllegalStateException(
                    "This connection is already authenticated."
            );
        }

        String identifier = requiredString(payload, "identifier");
        String password = requiredString(payload, "password");

        if ((identifier.startsWith("+") || identifier.chars().allMatch(Character::isDigit))
                && !PhoneValidator.isValid(identifier)) {
            throw new IllegalArgumentException(PhoneValidator.PHONE_ERROR_MESSAGE);
        }

        User user = userDAO.authenticateByIdentifier(identifier, password);

        if (user == null) {
            throw new IllegalArgumentException(
                    "Wrong phone number, username, or password."
            );
        }

        // Keep ClientManager registration: presence, messages and call signaling rely on it.
        clientManager.selectUser(this, user.getId(), repository);
        userDAO.updateUserStatus(user.getId(), true);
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

        String fullName = requiredString(payload, "fullName");
        String username = requiredString(payload, "username");
        String phoneNumber = requiredString(payload, "phoneNumber");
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

        if (!PhoneValidator.isValid(phoneNumber)) {
            throw new IllegalArgumentException(PhoneValidator.PHONE_ERROR_MESSAGE);
        }

        if (password.length() < 8 || password.length() > 72) {
            throw new IllegalArgumentException(
                    "Password must contain 8 to 72 characters."
            );
        }

        if (userDAO.findByPhoneNumber(phoneNumber) != null) {
            throw new IllegalArgumentException(
                    "That phone number is already registered."
            );
        }

        if (userDAO.findByUsername(username) != null) {
            throw new IllegalArgumentException(
                    "That username is already taken."
            );
        }

        User newUser = new User(username, fullName, phoneNumber, password);

        if (!userDAO.addUser(newUser)) {
            throw new IllegalArgumentException("The account could not be created.");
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

        // SCRUM-20: les uploads partiels appartiennent à l'utilisateur qui part.
        abortAllUploads();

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
        userDAO.updateUserStatus(loggedUserId, false);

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

        if (!PhoneValidator.isValid(phone)) {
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
                // Temporary local integration only; the authentication module will replace this selection.
                case "SELECT_USER" -> selectUser(requiredLong(payload, "userId"));
                case "LIST_CONTACTS" -> repository.listContacts(requireUser());
                case "ADD_CONTACT" -> repository.addContact(requireUser(), requiredString(payload, "identity"));
                case "LIST_CONVERSATIONS" -> repository.listConversations(requireUser());
                case "OPEN_CONVERSATION" -> repository.openDirectConversation(requireUser(), requiredLong(payload, "contactUserId"));
                case "LIST_MESSAGES" -> repository.listMessages(requireUser(), requiredLong(payload, "conversationId"));
                case "SEND_MESSAGE" -> sendChatMessage(requireUser(), requiredLong(payload, "conversationId"), requiredString(payload, "content"));
                case "SEND_ATTACHMENT" -> sendAttachment(requireUser(), payload);
                case "MARK_READ" -> Map.of("updated", messageRepository.markAsRead(requireUser(), requiredLong(payload, "conversationId")));
                case "SET_VIEWING" -> {
                    long conversationId = payload.has("conversationId") ? payload.get("conversationId").getAsLong() : 0;
                    long me = requireUser();
                    if (conversationId > 0) {
                        int updated = messageRepository.markAsRead(me, conversationId);
                        viewingConversationId = conversationId;
                        if (updated > 0) {
                            clientManager.publishEvent("MESSAGES_READ",
                                    Map.of("conversationId", conversationId, "readerId", me),
                                    repository.memberIds(conversationId));
                        }
                    } else {
                        viewingConversationId = 0;
                    }
                    yield Map.of("viewing", conversationId);
                }
                case "MARK_READ" -> {
                    long conversationId = requiredLong(payload, "conversationId");
                    int updated = messageRepository.markAsRead(requireUser(), conversationId);
                    if (updated > 0) {
                        clientManager.publishEvent("MESSAGES_READ",
                                Map.of("conversationId", conversationId, "readerId", requireUser()),
                                repository.memberIds(conversationId));
                    }
                    yield Map.of("updated", updated);
                }
                case "DELETE_MESSAGE" -> {
                    long conversationId = requiredLong(payload, "conversationId");
                    long messageId = requiredLong(payload, "messageId");
                    Set<Long> members = repository.memberIds(conversationId);
                    if (!members.contains(requireUser())) {
                        throw new IllegalArgumentException("You are not a member of this conversation.");
                    }
                    messageRepository.deleteMessage(requireUser(), messageId);
                    clientManager.publishEvent("MESSAGE_DELETED",
                            Map.of("conversationId", conversationId, "messageId", messageId), members);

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

                // SCRUM-20: même commande, l'historique contient maintenant les infos vocales.
                case "LIST_MESSAGES" ->
                        listMessagesWithVoice(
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
                    long deleterId = requireUser();
                    long messageId = requiredLong(payload, "messageId");

                    // SCRUM-20: mémorise le fichier audio (uniquement ses propres messages)...
                    String voicePath = voiceRepository.findOwnVoicePath(deleterId, messageId);

                    messageRepository.deleteMessage(deleterId, messageId);

                    // ... et le supprime du disque une fois la ligne réellement effacée.
                    if (voicePath != null) {
                        voiceStorage.deleteQuietly(voicePath);
                    }

                    yield Map.of("deleted", true);
                }

                case "LIST_PARTICIPANTS" ->
                        conversationRepository.getParticipants(
                                requireUser(),
                                requiredLong(payload, "conversationId")
                        );

                // ---------------- SCRUM-20: messages vocaux ----------------

                case "VOICE_UPLOAD_START" ->
                        voiceUploadStart(requireUser(), payload);

                case "VOICE_UPLOAD_CHUNK" ->
                        voiceUploadChunk(requireUser(), payload);

                case "VOICE_UPLOAD_COMPLETE" ->
                        voiceUploadComplete(requireUser(), payload);

                case "VOICE_UPLOAD_ABORT" ->
                        voiceUploadAbort(requireUser(), payload);

                case "VOICE_DOWNLOAD_CHUNK" ->
                        voiceDownloadChunk(requireUser(), payload);

                // ---------------- appels (inchangé) ----------------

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

                // Diagnostic: affiche la commande réellement reçue.
                default -> {
                    System.err.println("Unknown command received: [" + request.type() + "]");
                    throw new IllegalArgumentException("Unknown command: " + request.type());
                }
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

            // Diagnostic: sans cette trace, les erreurs inattendues sont invisibles.
            exception.printStackTrace();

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
        deliverPending();

        return user;
    }
    private void deliverPending() {
        try {
            for (var conversation : repository.listConversations(userId)) {
                if (messageRepository.markDelivered(userId, conversation.getId()) > 0) {
                    clientManager.publishEvent("MESSAGES_DELIVERED",
                            Map.of("conversationId", conversation.getId(), "readerId", userId),
                            repository.memberIds(conversation.getId()));
                }
            }
        } catch (SQLException exception) {
            System.err.println("Could not mark pending messages as delivered.");
        }
    }



    private Message sendChatMessage(
            long senderId,
            long conversationId,
            String content
    ) throws SQLException {

        Set<Long> members = repository.memberIds(conversationId);
        Message message = repository.sendMessage(senderId, conversationId, content);
        for (long memberId : members) {
            if (memberId == senderId) continue;
            if (clientManager.isViewing(memberId, conversationId)) {
                messageRepository.markAsRead(memberId, conversationId);
                message.setStatus(MessageStatus.READ);
                clientManager.publishEvent("MESSAGES_READ",
                        Map.of("conversationId", conversationId, "readerId", memberId), members);
            } else if (clientManager.isOnline(memberId)) {
                messageRepository.markDelivered(memberId, conversationId);
                if (message.getStatus() != MessageStatus.READ) message.setStatus(MessageStatus.DELIVERED);
                clientManager.publishEvent("MESSAGES_DELIVERED",
                        Map.of("conversationId", conversationId, "readerId", memberId), members);
            }
        }
        clientManager.publishMessage(message, members);

        return message;
    }
    private Message sendAttachment(long senderId, JsonObject payload) throws SQLException {
        long conversationId = requiredLong(payload, "conversationId");
        String fileName = requiredString(payload, "fileName");
        String storedName = requiredString(payload, "storedName");
        String type = requiredString(payload, "fileType");
        String mimeType = requiredString(payload, "mimeType");
        long fileSize = requiredLong(payload, "fileSize");

        FileType fileType;
        try {
            fileType = FileType.valueOf(type);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid file type.");
        }

        if (fileType == FileType.AUDIO) {
            throw new IllegalArgumentException("Audio is not supported by this upload.");
        }

        if (!Set.of("IMAGE", "VIDEO", "FILE").contains(type)) {
            throw new IllegalArgumentException("Unsupported file type.");
        }

        Path filePath = mediaStorageDirectory.resolve(storedName).normalize();

        if (!filePath.startsWith(mediaStorageDirectory)
                || !Files.isRegularFile(filePath)) {
            throw new IllegalArgumentException("Uploaded file not found.");
        }

        Set<Long> members = repository.memberIds(conversationId);

        Message message = repository.saveAttachment(
                senderId,
                conversationId,
                fileName,
                fileName,
                filePath.toString(),
                fileType,
                mimeType,
                fileSize
        );

        clientManager.publishMessage(message, members);
        return message;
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

    /** SCRUM-20: comme requiredLong, mais 0 est autorisé (index de chunk, offset). */
    private static long requiredNonNegativeLong(
            JsonObject payload,
            String name
    ) {

        try {
            long value = payload.get(name).getAsLong();

            if (value < 0) {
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

        String value = payload.get(name).getAsString().trim();

        if (value.isEmpty()) {
            throw new IllegalArgumentException(name + " is required.");
        }

        return value;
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