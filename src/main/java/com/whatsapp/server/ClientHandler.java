package com.whatsapp.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.whatsapp.dao.UserDAO;
import com.whatsapp.media.WebRtcSignaling;
import com.whatsapp.model.Message;
import com.whatsapp.model.FileType;
import com.whatsapp.model.User;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.protocol.Protocol.Envelope;
import com.whatsapp.repository.ChatRepository;
import com.whatsapp.model.MessageStatus;
import com.whatsapp.repository.ConversationRepository;
import com.whatsapp.repository.MessageRepository;
import com.whatsapp.repository.VoiceRepository;
import com.whatsapp.util.PhoneValidator;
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
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
    private final Path mediaStorageDirectory;

    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;

    // --- SCRUM-20: messages vocaux ---
    private final VoiceRepository voiceRepository;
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
        this(socket, clientManager, repository,
                new UserDAO(), new CallManager(), null);
    }

    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            UserDAO userDAO
    ) {
        this(socket, clientManager, repository,
                userDAO, new CallManager(), null);
    }

    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            CallManager callManager,
            WebRtcSignaling webRtcSignaling
    ) {
        this(socket, clientManager, repository,
                new UserDAO(), callManager, webRtcSignaling);
    }

    /**
     * Main constructor.
     */
    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            UserDAO userDAO,
            CallManager callManager,
            WebRtcSignaling webRtcSignaling
    ) {
        this(
                socket,
                clientManager,
                repository,
                userDAO,
                callManager,
                webRtcSignaling,
                Path.of("uploads")
        );
    }

    /**
     * Constructor compatible with Server.java.
     */
    public ClientHandler(
            Socket socket,
            ClientManager clientManager,
            ChatRepository repository,
            UserDAO userDAO,
            CallManager callManager,
            WebRtcSignaling webRtcSignaling,
            Path mediaStorageDirectory
    ) {
        this.socket = socket;
        this.clientManager = clientManager;
        this.repository = repository;
        messageRepository = new MessageRepository(repository.connections());
        conversationRepository = new ConversationRepository(repository.connections());
        voiceRepository = new VoiceRepository(repository.connections());
        this.userDAO = userDAO != null ? userDAO : new UserDAO();
        this.callManager = callManager != null ? callManager : new CallManager();

        this.webRtcSignaling = webRtcSignaling != null
                ? webRtcSignaling
                : new WebRtcSignaling(this.callManager, clientManager);

        this.mediaStorageDirectory = mediaStorageDirectory
                .toAbsolutePath()
                .normalize();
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

                leaveAllCalls(disconnectedUserId);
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

        leaveAllCalls(loggedUserId);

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

                case "SAVE_GROUP", "LEAVE_GROUP" -> {
                    long actor = requireAuthenticatedActor();
                    var edit = Protocol.JSON.fromJson(payload, com.whatsapp.model.GroupEdit.class);
                    var change = new com.whatsapp.repository.GroupRepository(repository)
                            .save(actor, edit, "LEAVE_GROUP".equals(request.type()));
                    clientManager.publishEvent("GROUP_CHANGED", Map.of("conversationId", change.id()), change.notifyUsers());
                    yield change.id();
                }

                case "OPEN_CONVERSATION" ->
                        repository.openDirectConversation(
                                requireUser(),
                                requiredLong(payload, "contactUserId")
                        );

                // SCRUM-20: the history also contains voice-message metadata.
                case "LIST_MESSAGES" ->
                        listMessagesWithVoice(
                                requireUser(),
                                requiredLong(payload, "conversationId")
                        );
                case "SEND_ATTACHMENT" ->
                        sendAttachment(requireUser(), payload);
                case "SEND_MESSAGE" ->
                        sendChatMessage(
                                requireUser(),
                                requiredLong(payload, "conversationId"),
                                requiredString(payload, "content")
                        );

                case "SET_VIEWING" -> {
                    long conversationId = payload.has("conversationId")
                            ? payload.get("conversationId").getAsLong()
                            : 0;
                    long me = requireUser();

                    if (conversationId > 0) {
                        int updated = messageRepository.markAsRead(me, conversationId);
                        viewingConversationId = conversationId;

                        if (updated > 0) {
                            clientManager.publishEvent(
                                    "MESSAGES_READ",
                                    Map.of(
                                            "conversationId", conversationId,
                                            "readerId", me
                                    ),
                                    repository.memberIds(conversationId)
                            );
                        }
                    } else {
                        viewingConversationId = 0;
                    }

                    yield Map.of("viewing", conversationId);
                }

                case "MARK_READ" -> {
                    long conversationId =
                            requiredLong(payload, "conversationId");
                    long me = requireUser();

                    int updated =
                            messageRepository.markAsRead(me, conversationId);

                    if (updated > 0) {
                        clientManager.publishEvent(
                                "MESSAGES_READ",
                                Map.of(
                                        "conversationId", conversationId,
                                        "readerId", me
                                ),
                                repository.memberIds(conversationId)
                        );
                    }

                    yield Map.of("updated", updated);
                }

                case "DELETE_MESSAGE", "HIDE_MESSAGE" -> {
                    long actor = requireAuthenticatedActor();
                    long messageId = requiredLong(payload, "messageId");
                    Long expected = payload.has("conversationId") ? requiredLong(payload, "conversationId") : null;
                    boolean everyone = request.type().equals("DELETE_MESSAGE");
                    repository.ensureWorkspace();
                    String voice = everyone ? voiceRepository.findOwnVoicePath(actor, messageId) : null;
                    var deletion = messageRepository.deleteMessage(actor, messageId, expected, everyone);
                    if (voice != null) voiceStorage.deleteQuietly(voice);
                    clientManager.publishEvent("MESSAGE_DELETED", Map.of(
                            "messageId", messageId, "conversationId", deletion.conversationId(),
                            "everyone", everyone), deletion.recipients());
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

                case "START_CALL" -> {
                    long receiverId = payload.has("receiverId")
                            ? payload.get("receiverId").getAsLong()
                            : 0;

                    long groupId = payload.has("groupId")
                            ? payload.get("groupId").getAsLong()
                            : 0;

                    // Appel de groupe : receiverId doit être égal à 0.
                    if (groupId > 0 && receiverId != 0) {
                        throw new IllegalArgumentException(
                                "Invalid receiver for group call."
                        );
                    }

                    // Appel individuel : receiverId doit être positif.
                    if (groupId == 0 && receiverId <= 0) {
                        throw new IllegalArgumentException(
                                "Invalid receiver id."
                        );
                    }

                    if (groupId < 0) {
                        throw new IllegalArgumentException(
                                "Invalid group id."
                        );
                    }

                    yield startCall(
                            requireUser(),
                            receiverId,
                            parseCallType(requiredString(payload, "callType")),
                            groupId
                    );
                }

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

        } catch (RuntimeException | IOException exception) {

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

    private long requireAuthenticatedActor() {
        long id = requireUser();
        if (authenticatedUser == null || authenticatedUser.getId() != id)
            throw new IllegalArgumentException("Sign in to perform this action.");
        return id;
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
        Message message =
                repository.sendMessage(senderId, conversationId, content);

        for (long memberId : members) {
            if (memberId == senderId) {
                continue;
            }

            if (clientManager.isViewing(memberId, conversationId)) {
                messageRepository.markAsRead(memberId, conversationId);
                message.setStatus(MessageStatus.READ);

                clientManager.publishEvent(
                        "MESSAGES_READ",
                        Map.of(
                                "conversationId", conversationId,
                                "readerId", memberId
                        ),
                        members
                );
            } else if (clientManager.isOnline(memberId)) {
                messageRepository.markDelivered(memberId, conversationId);

                if (message.getStatus() != MessageStatus.READ) {
                    message.setStatus(MessageStatus.DELIVERED);
                }

                clientManager.publishEvent(
                        "MESSAGES_DELIVERED",
                        Map.of(
                                "conversationId", conversationId,
                                "readerId", memberId
                        ),
                        members
                );
            }
        }
        clientManager.publishMessage(message, members);

        return message;
    }

    private Message sendAttachment(
            long senderId,
            JsonObject payload
    ) throws SQLException, IOException {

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

        if (!Set.of("IMAGE", "VIDEO", "FILE").contains(type)) {
            throw new IllegalArgumentException("Unsupported file type.");
        }

        if (fileSize <= 0 || fileSize > 100L * 1024 * 1024) {
            throw new IllegalArgumentException("Invalid file size.");
        }

        if (!storedName.matches("[a-fA-F0-9-]+\\.[a-zA-Z0-9]+")) {
            throw new IllegalArgumentException("Invalid stored file name.");
        }

        Path filePath = mediaStorageDirectory.resolve(storedName).normalize();

        if (!filePath.startsWith(mediaStorageDirectory)
                || !Files.isRegularFile(filePath)
                || Files.size(filePath) != fileSize) {
            throw new IllegalArgumentException("Uploaded file not found or invalid.");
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

    // =========================================================
    // SCRUM-20 : MESSAGES VOCAUX
    // =========================================================

    /** Requête d'historique existante (membre vérifié dedans), plus les infos vocales. */
    private List<Message> listMessagesWithVoice(
            long requesterId,
            long conversationId
    ) throws SQLException {

        List<Message> messages = repository.listMessages(requesterId, conversationId);
        voiceRepository.enrichVoiceInfo(messages);

        return messages;
    }

    private Map<String, Object> voiceUploadStart(
            long uploaderId,
            JsonObject payload
    ) throws SQLException {

        long conversationId = requiredLong(payload, "conversationId");
        long totalSize = requiredLong(payload, "totalSize");

        if (totalSize <= 44 || totalSize > VoiceStorageService.MAX_FILE_BYTES) {
            throw new IllegalArgumentException(
                    "The voice message is empty or too large."
            );
        }

        if (uploads.size() >= MAX_PARALLEL_UPLOADS) {
            throw new IllegalStateException(
                    "Too many voice uploads are in progress."
            );
        }

        if (!repository.memberIds(conversationId).contains(uploaderId)) {
            throw new IllegalArgumentException(
                    "You are not a member of this conversation."
            );
        }

        Path temp = null;

        try {
            temp = voiceStorage.newTempFile();

            VoiceUploadSession session =
                    new VoiceUploadSession(uploaderId, conversationId, totalSize, temp);

            uploads.put(session.uploadId(), session);

            return Map.of(
                    "uploadId", session.uploadId(),
                    "chunkSize", VoiceStorageService.UPLOAD_CHUNK_BYTES,
                    "maxBytes", VoiceStorageService.MAX_FILE_BYTES
            );

        } catch (IOException exception) {
            if (temp != null) voiceStorage.deleteQuietly(temp);
            throw storageFailure(exception);
        }
    }

    private Map<String, Object> voiceUploadChunk(
            long uploaderId,
            JsonObject payload
    ) {

        VoiceUploadSession session =
                ownedUpload(uploaderId, requiredString(payload, "uploadId"));

        long index = requiredNonNegativeLong(payload, "index");

        byte[] data;

        try {
            data = Base64.getDecoder().decode(requiredString(payload, "data"));

        } catch (IllegalArgumentException exception) {
            discardUpload(session);
            throw new IllegalArgumentException("Invalid chunk encoding.");
        }

        try {
            session.append(index, data);

        } catch (IOException exception) {
            discardUpload(session);
            throw storageFailure(exception);

        } catch (IllegalArgumentException exception) {
            // Violation du protocole : on abandonne tout l'upload.
            discardUpload(session);
            throw exception;
        }

        return Map.of(
                "uploadId", session.uploadId(),
                "received", session.received()
        );
    }

    private Message voiceUploadComplete(
            long uploaderId,
            JsonObject payload
    ) throws SQLException {

        VoiceUploadSession session =
                ownedUpload(uploaderId, requiredString(payload, "uploadId"));

        uploads.remove(session.uploadId());
        session.close();

        VoiceStorageService.StoredVoice stored = null;
        Message message;

        try {
            if (!session.isComplete()) {
                throw new IllegalArgumentException(
                        "The voice upload is incomplete."
                );
            }

            // Valide l'en-tête WAV (16 kHz / 16 bits / mono) et la durée.
            stored = voiceStorage.store(session.tempFile());

            message = voiceRepository.saveVoiceMessage(
                    uploaderId,
                    session.conversationId(),
                    stored.fileName(),
                    stored.relativePath(),
                    VoiceStorageService.MIME_TYPE,
                    stored.size()
            );

        } catch (IOException exception) {
            throw storageFailure(exception);

        } catch (SQLException | RuntimeException exception) {
            // Ne laisse pas de fichier audio orphelin si l'insertion en base a échoué.
            if (stored != null) {
                voiceStorage.deleteQuietly(stored.relativePath());
            }
            throw exception;

        } finally {
            // Sans effet si le fichier a été déplacé vers son emplacement final.
            voiceStorage.deleteQuietly(session.tempFile());
        }

        // Le message est enregistré : un problème de notification ne doit pas le transformer en échec.
        try {
            clientManager.publishMessage(
                    message,
                    repository.memberIds(message.getConversationId())
            );

        } catch (SQLException exception) {
            System.err.println(
                    "[Voice] Message " + message.getId()
                            + " saved but could not be broadcast: "
                            + exception.getMessage()
            );
        }

        return message;
    }

    private Map<String, Object> voiceUploadAbort(
            long uploaderId,
            JsonObject payload
    ) {

        VoiceUploadSession session = uploads.get(requiredString(payload, "uploadId"));

        if (session != null && session.userId() == uploaderId) {
            discardUpload(session);
        }

        return Map.of("aborted", true);
    }

    private Map<String, Object> voiceDownloadChunk(
            long requesterId,
            JsonObject payload
    ) throws SQLException {

        long attachmentId = requiredLong(payload, "attachmentId");
        long offset = requiredNonNegativeLong(payload, "offset");

        int length = (int) Math.min(
                requiredLong(payload, "length"),
                VoiceStorageService.DOWNLOAD_CHUNK_BYTES
        );

        // Autorisation : l'utilisateur doit appartenir à la conversation de ce message.
        VoiceRepository.VoiceFile file =
                voiceRepository.findForDownload(requesterId, attachmentId);

        Path path = voiceStorage.resolve(file.filePath());

        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {

            long total = raf.length();

            if (offset > total) {
                throw new IllegalArgumentException("Invalid offset.");
            }

            int toRead = (int) Math.min(length, total - offset);

            byte[] buffer = new byte[toRead];
            raf.seek(offset);
            raf.readFully(buffer);

            return Map.of(
                    "data", Base64.getEncoder().encodeToString(buffer),
                    "offset", offset,
                    "length", toRead,
                    "totalSize", total,
                    "eof", offset + toRead >= total
            );

        } catch (IOException exception) {
            throw storageFailure(exception);
        }
    }

    private VoiceUploadSession ownedUpload(long uploaderId, String uploadId) {

        VoiceUploadSession session = uploads.get(uploadId);

        if (session == null || session.userId() != uploaderId) {
            throw new IllegalArgumentException("Unknown voice upload.");
        }

        return session;
    }

    private void discardUpload(VoiceUploadSession session) {
        uploads.remove(session.uploadId());
        session.discard();
    }

    private void abortAllUploads() {
        for (VoiceUploadSession session : new ArrayList<>(uploads.values())) {
            discardUpload(session);
        }
    }

    private static IllegalStateException storageFailure(IOException exception) {
        System.err.println("[Voice] Storage error: " + exception);
        return new IllegalStateException(
                "The server could not store or read the voice message."
        );
    }

    // =========================================================
    // APPELS (inchangé)
    // =========================================================

    private Map<String, Object> startCall(
            long callerId,
            long receiverId,
            CallRoom.CallType callType,
            long groupId
    ) throws SQLException {

        // CAS 1 : démarrage d'une réunion de groupe
        if (groupId > 0) {

            // Vérifier que l'appelant appartient au groupe.
            var group = repository.listConversations(callerId).stream()
                    .filter(chat -> chat.getId() == groupId && chat.isGroup())
                    .findFirst()
                    .orElseThrow(() ->
                            new IllegalArgumentException(
                                    "You are not a member of this group."
                            )
                    );

            // Récupérer les membres connectés et disponibles.
            Set<Long> invitees = new LinkedHashSet<>();

            for (User member : group.getParticipants()) {

                long memberId = member.getId();

                if (memberId != callerId
                        && clientManager.isOnline(memberId)
                        && !callManager.isUserBusy(memberId)) {

                    invitees.add(memberId);
                }
            }

            if (invitees.isEmpty()) {
                throw new IllegalStateException(
                        "No group member is currently available for the meeting."
                );
            }

            // Créer une seule salle pour tous les participants.
            CallRoom room = callManager.createGroupCall(
                    callerId,
                    groupId,
                    callType,
                    invitees
            );

            Map<String, Object> invitation = Map.of(
                    "callId", room.getCallId(),
                    "callerId", callerId,
                    "groupId", groupId,
                    "callType", room.getCallType().name(),
                    "status", room.getStatus().name()
            );

            // Envoyer une invitation à chaque membre disponible.
            int deliveredCount = 0;

            for (Long inviteeId : invitees) {

                boolean delivered = clientManager.sendToUser(
                        inviteeId,
                        Envelope.event("INCOMING_CALL", invitation)
                );

                if (delivered) {
                    deliveredCount++;
                } else {
                    // Le membre s'est déconnecté entre-temps.
                    callManager.rejectCall(room.getCallId(), inviteeId);
                }
            }

            if (deliveredCount == 0) {
                // Le dernier refus ci-dessus a pu déjà fermer la salle.
                if (callManager.getCall(room.getCallId()) != null) {
                    callManager.endCall(room.getCallId(), callerId);
                }

                throw new IllegalStateException(
                        "No invitation could be delivered."
                );
            }

            return Map.of(
                    "callId", room.getCallId(),
                    "callType", room.getCallType().name(),
                    "status", room.getStatus().name(),
                    "groupId", groupId,
                    "invitedCount", deliveredCount
            );
        }

        // CAS 2 : appel individuel (fonctionnement existant)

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
                "groupId", groupId,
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

        CallManager.Outcome outcome = callManager.join(callId, userId);

        notifyUsers(
                outcome.recipients(),
                "CALL_ACCEPTED",
                Map.of(
                        "callId", callId,
                        "userId", userId
                )
        );

        // "participants" : membres déjà présents, auxquels le nouveau venu se connecte.
        return Map.of(
                "callId", callId,
                "status", outcome.room().getStatus().name(),
                "participants", outcome.peers()
        );
    }

    private Map<String, Object> rejectCall(
            long userId,
            String callId
    ) {

        CallManager.Outcome outcome = callManager.decline(callId, userId);
        String status = outcome.room().getStatus().name();

        notifyUsers(
                outcome.recipients(),
                "CALL_REJECTED",
                Map.of(
                        "callId", callId,
                        "userId", userId,
                        "status", status
                )
        );

        return Map.of(
                "callId", callId,
                "status", status
        );
    }

    private Map<String, Object> endCall(
            long userId,
            String callId
    ) {

        CallManager.Outcome outcome = callManager.leave(callId, userId);
        notifyDeparture(outcome, userId);

        return Map.of(
                "callId", callId,
                "status", outcome.room().getStatus().name()
        );
    }

    /** Déconnexion ou déconnexion volontaire : quitter tous les appels en cours. */
    private void leaveAllCalls(long departedUserId) {
        for (CallManager.Outcome outcome : callManager.removeUserFromAllCalls(departedUserId)) {
            notifyDeparture(outcome, departedUserId);
        }
    }

    private void notifyDeparture(CallManager.Outcome outcome, long departedUserId) {
        notifyUsers(
                outcome.recipients(),
                outcome.ended() ? "CALL_ENDED" : "CALL_PARTICIPANT_LEFT",
                Map.of(
                        "callId", outcome.room().getCallId(),
                        "userId", departedUserId
                )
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

    private void notifyUsers(
            Set<Long> recipients,
            String eventType,
            Map<String, Object> payload
    ) {

        Envelope event = Envelope.event(eventType, payload);

        for (Long recipientId : recipients) {
            clientManager.sendToUser(recipientId, event);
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