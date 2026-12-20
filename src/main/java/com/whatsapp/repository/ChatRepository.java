
package com.whatsapp.repository;

import com.whatsapp.database.DatabaseConnection;
import com.whatsapp.model.Attachment;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.MessageStatus;
import com.whatsapp.model.User;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import com.whatsapp.model.FileType;
import com.whatsapp.model.Attachment;
import com.whatsapp.model.FileType;
/** Database operations used by the socket server. No JDBC work belongs on the UI thread. */
public class ChatRepository {
    private static final String USER_COLUMNS = "u.id, u.username, u.full_name, u.phone_number, "
            + "u.profile_picture, u.is_online, u.last_seen, u.created_at";
    private static final String MESSAGE_COLUMNS =
            "m.*, u.full_name AS sender_name, "
                    + "a.id AS attachment_id, "
                    + "a.file_name, a.file_path, a.file_type, "
                    + "a.mime_type, a.file_size, a.uploaded_at";
    public static final int MAX_MESSAGE_LENGTH = 10000;
    public static final int HISTORY_LIMIT = 200;

    @FunctionalInterface
    public interface ConnectionProvider {
        Connection open() throws SQLException;
    }

    private final ConnectionProvider connections;
    private final AttachmentRepository attachmentRepository;

    public ChatRepository() {
        this(new DatabaseConnection()::openConnection);
    }

    public ChatRepository(ConnectionProvider connections) {
        this.connections = Objects.requireNonNull(connections);
        this.attachmentRepository = new AttachmentRepository(connections);
    }

    /** Temporary existing-user selection while authentication is developed separately. */
    public List<User> listUsers() throws SQLException {
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT " + USER_COLUMNS + " FROM users u ORDER BY u.full_name, u.id");
             ResultSet result = statement.executeQuery()) {

            List<User> users = new ArrayList<>();

            while (result.next()) {
                users.add(readUser(result));
            }

            return users;
        }
    }

    public User findUser(long userId) throws SQLException {
        requireId(userId);

        try (Connection connection = connections.open()) {
            return findUser(connection, userId);
        }
    }

    public List<User> listContacts(long userId) throws SQLException {
        requireId(userId);

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT " + USER_COLUMNS + " FROM contacts c "
                             + "JOIN users u ON u.id = c.contact_user_id "
                             + "WHERE c.user_id = ? "
                             + "ORDER BY u.full_name, u.id")) {

            statement.setLong(1, userId);

            try (ResultSet result = statement.executeQuery()) {
                List<User> users = new ArrayList<>();

                while (result.next()) {
                    users.add(readUser(result));
                }

                return users;
            }
        }
    }

    public User addContact(long userId, String usernameOrPhone) throws SQLException {
        requireId(userId);

        String search = requiredText(
                usernameOrPhone,
                "Username or phone number",
                50
        );

        try (Connection connection = connections.open()) {

            User contact;

            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + USER_COLUMNS
                            + " FROM users u "
                            + "WHERE u.username = ? OR u.phone_number = ?")) {

                statement.setString(1, search);
                statement.setString(2, search);

                try (ResultSet result = statement.executeQuery()) {

                    if (!result.next()) {
                        throw new IllegalArgumentException(
                                "No user has that username or phone number."
                        );
                    }

                    contact = readUser(result);

                    if (result.next()) {
                        throw new IllegalArgumentException(
                                "More than one user matches. Use the exact username."
                        );
                    }
                }
            }

            if (contact.getId() == userId) {
                throw new IllegalArgumentException(
                        "Choose another user as your contact."
                );
            }

            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO contacts (user_id, contact_user_id) VALUES (?, ?) "
                            + "ON DUPLICATE KEY UPDATE id = id")) {

                statement.setLong(1, userId);
                statement.setLong(2, contact.getId());

                statement.executeUpdate();
            }

            return contact;
        }
    }

    public List<Conversation> listConversations(long userId) throws SQLException {
        requireId(userId);

        String sql = "SELECT c.id, c.created_at, c.updated_at, "
                + "(SELECT GROUP_CONCAT(u.full_name ORDER BY u.full_name SEPARATOR ', ') "
                + "FROM conversation_members cm "
                + "JOIN users u ON u.id = cm.user_id "
                + "WHERE cm.conversation_id = c.id AND cm.user_id <> ?) AS title "
                + "FROM conversations c "
                + "JOIN conversation_members own ON own.conversation_id = c.id "
                + "WHERE own.user_id = ? "
                + "ORDER BY c.updated_at DESC, c.id DESC";

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {

            statement.setLong(1, userId);
            statement.setLong(2, userId);

            try (ResultSet result = statement.executeQuery()) {

                List<Conversation> conversations = new ArrayList<>();

                while (result.next()) {
                    conversations.add(readConversation(result));
                }

                return conversations;
            }
        }
    }

    public Conversation openDirectConversation(
            long userId,
            long contactUserId
    ) throws SQLException {

        requireId(userId);
        requireId(contactUserId);

        if (userId == contactUserId) {
            throw new IllegalArgumentException(
                    "Choose another user to start a conversation."
            );
        }

        try (Connection connection = connections.open()) {

            connection.setAutoCommit(false);

            try {

                // Lock both users in a stable order so concurrent requests cannot create duplicates.
                try (PreparedStatement lock = connection.prepareStatement(
                        "SELECT id FROM users WHERE id IN (?, ?) ORDER BY id FOR UPDATE")) {

                    lock.setLong(1, Math.min(userId, contactUserId));
                    lock.setLong(2, Math.max(userId, contactUserId));

                    try (ResultSet result = lock.executeQuery()) {

                        int count = 0;

                        while (result.next()) {
                            count++;
                        }

                        if (count != 2) {
                            throw new IllegalArgumentException(
                                    "The selected user no longer exists."
                            );
                        }
                    }
                }

                Conversation conversation = findDirectConversation(
                        connection,
                        userId,
                        contactUserId
                );

                if (conversation == null) {

                    long id;

                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO conversations () VALUES ()",
                            Statement.RETURN_GENERATED_KEYS)) {

                        insert.executeUpdate();
                        id = generatedId(insert);
                    }

                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO conversation_members "
                                    + "(conversation_id, user_id) VALUES (?, ?), (?, ?)")) {

                        insert.setLong(1, id);
                        insert.setLong(2, userId);
                        insert.setLong(3, id);
                        insert.setLong(4, contactUserId);

                        insert.executeUpdate();
                    }

                    conversation = findDirectConversation(
                            connection,
                            userId,
                            contactUserId
                    );
                }

                connection.commit();

                return conversation;

            } catch (SQLException | RuntimeException e) {
                rollback(connection, e);
                throw e;
            }
        }
    }

    public List<Message> listMessages(
            long userId,
            long conversationId
    ) throws SQLException {

        requireId(userId);
        requireId(conversationId);

        try (Connection connection = connections.open()) {

            requireMember(connection, userId, conversationId);

            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + MESSAGE_COLUMNS + " FROM messages m "
                            + "JOIN users u ON u.id = m.sender_id "
                            + "LEFT JOIN attachments a ON a.message_id = m.id "
                            + "WHERE m.conversation_id = ? ORDER BY m.id DESC LIMIT ?")) {
                statement.setLong(1, conversationId);
                statement.setInt(2, HISTORY_LIMIT);

                try (ResultSet result = statement.executeQuery()) {

                    List<Message> messages = new ArrayList<>();

                    while (result.next()) {
                        messages.add(readMessage(result));
                    }

                    Collections.reverse(messages);

                    return messages;
                }
            }
        }
    }

    public Message sendMessage(
            long userId,
            long conversationId,
            String content
    ) throws SQLException {

        requireId(userId);
        requireId(conversationId);

        if (content == null
                || content.isBlank()
                || content.length() > MAX_MESSAGE_LENGTH) {

            throw new IllegalArgumentException(
                    "Messages must contain 1 to "
                            + MAX_MESSAGE_LENGTH
                            + " characters."
            );
        }

        try (Connection connection = connections.open()) {

            connection.setAutoCommit(false);

            try {

                requireMember(connection, userId, conversationId);

                long messageId;

                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO messages "
                                + "(conversation_id, sender_id, content, status) "
                                + "VALUES (?, ?, ?, 'SENT')",
                        Statement.RETURN_GENERATED_KEYS)) {

                    statement.setLong(1, conversationId);
                    statement.setLong(2, userId);
                    statement.setString(3, content);

                    statement.executeUpdate();

                    messageId = generatedId(statement);
                }

                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE conversations "
                                + "SET updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {

                    statement.setLong(1, conversationId);

                    statement.executeUpdate();
                }

                Message message;

                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT " + MESSAGE_COLUMNS + " FROM messages m "
                                + "JOIN users u ON u.id = m.sender_id "
                                + "LEFT JOIN attachments a ON a.message_id = m.id "
                                + "WHERE m.id = ?")) {

                    statement.setLong(1, messageId);

                    try (ResultSet result = statement.executeQuery()) {

                        if (!result.next()) {
                            throw new SQLException(
                                    "The saved message could not be retrieved."
                            );
                        }

                        message = readMessage(result);
                    }
                }

                connection.commit();

                return message;

            } catch (SQLException | RuntimeException e) {
                rollback(connection, e);
                throw e;
            }
        }
    }
    public Message  saveAttachment(
            long userId,
            long conversationId,
            String content,
            String fileName,
            String filePath,
            FileType fileType,
            String mimeType,
            long fileSize
    ) throws SQLException {

        requireId(userId);
        requireId(conversationId);

        String safeName = requiredText(fileName, "File name", 255);
        String safePath = requiredText(filePath, "File path", 500);

        if (fileType == null || fileType == FileType.AUDIO) {
            throw new IllegalArgumentException("Only images, videos and documents are supported.");
        }

        if (fileSize <= 0) {
            throw new IllegalArgumentException("Invalid file size.");
        }

        try (Connection connection = connections.open()) {
            connection.setAutoCommit(false);

            try {
                requireMember(connection, userId, conversationId);

                long messageId;

                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO messages (conversation_id, sender_id, content, status) "
                                + "VALUES (?, ?, ?, 'SENT')",
                        Statement.RETURN_GENERATED_KEYS)) {

                    statement.setLong(1, conversationId);
                    statement.setLong(2, userId);
                    statement.setString(3, content == null || content.isBlank()
                            ? safeName : content);

                    statement.executeUpdate();
                    messageId = generatedId(statement);
                }


                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO attachments "
                                + "(message_id, file_name, file_path, file_type, mime_type, file_size) "
                                + "VALUES (?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {

                    statement.setLong(1, messageId);
                    statement.setString(2, safeName);
                    statement.setString(3, safePath);
                    statement.setString(4, fileType.name());
                    statement.setString(5, mimeType);
                    statement.setLong(6, fileSize);

                    statement.executeUpdate();
                }

                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE conversations SET updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                    statement.setLong(1, conversationId);
                    statement.executeUpdate();
                }

                Message message;

                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT " + MESSAGE_COLUMNS + " FROM messages m "
                                + "JOIN users u ON u.id = m.sender_id "
                                + "LEFT JOIN attachments a ON a.message_id = m.id "
                                + "WHERE m.id = ?")) {

                    statement.setLong(1, messageId);

                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            throw new SQLException("The attachment message could not be retrieved.");
                        }

                        message = readMessage(result);
                    }
                }

                connection.commit();
                return message;

            } catch (SQLException | RuntimeException e) {
                rollback(connection, e);
                throw e;
            }
        }
    }
    /**
     * Save an attachment belonging to a message sent by the current user.
     */
    public Attachment saveAttachment(
            long userId,
            long conversationId,
            long messageId,
            Attachment attachment
    ) throws SQLException {

        requireId(userId);
        requireId(conversationId);
        requireId(messageId);

        Objects.requireNonNull(attachment, "Attachment cannot be null");

        try (Connection connection = connections.open()) {

            requireMember(connection, userId, conversationId);

            // Verify that the message belongs to this conversation
            // and was sent by the current user.
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM messages "
                            + "WHERE id = ? AND conversation_id = ? AND sender_id = ?")) {

                statement.setLong(1, messageId);
                statement.setLong(2, conversationId);
                statement.setLong(3, userId);

                try (ResultSet result = statement.executeQuery()) {

                    if (!result.next()) {
                        throw new IllegalArgumentException(
                                "The message does not belong to this user or conversation."
                        );
                    }
                }
            }
        }

        attachment.setMessageId(messageId);

        return attachmentRepository.save(attachment);
    }

    /**
     * Retrieve attachments belonging to a message.
     */
    public List<Attachment> listAttachments(
            long userId,
            long conversationId,
            long messageId
    ) throws SQLException {

        requireId(userId);
        requireId(conversationId);
        requireId(messageId);

        try (Connection connection = connections.open()) {

            requireMember(connection, userId, conversationId);

            // Verify that the requested message belongs to this conversation.
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM messages "
                            + "WHERE id = ? AND conversation_id = ?")) {

                statement.setLong(1, messageId);
                statement.setLong(2, conversationId);

                try (ResultSet result = statement.executeQuery()) {

                    if (!result.next()) {
                        throw new IllegalArgumentException(
                                "The selected message does not exist in this conversation."
                        );
                    }
                }
            }
        }

        return attachmentRepository.findByMessageId(messageId);
    }

    /** Server-internal routing information; client requests must first validate membership. */
    public Set<Long> memberIds(long conversationId) throws SQLException {
        requireId(conversationId);

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT user_id FROM conversation_members WHERE conversation_id = ?")) {

            statement.setLong(1, conversationId);

            try (ResultSet result = statement.executeQuery()) {

                Set<Long> ids = new LinkedHashSet<>();

                while (result.next()) {
                    ids.add(result.getLong(1));
                }

                return ids;
            }
        }
    }

    public void setOnline(long userId, boolean online) throws SQLException {
        requireId(userId);

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE users SET is_online = ?, "
                             + "last_seen = CURRENT_TIMESTAMP WHERE id = ?")) {

            statement.setBoolean(1, online);
            statement.setLong(2, userId);

            statement.executeUpdate();
        }
    }

    private User findUser(Connection connection, long userId) throws SQLException {

        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + USER_COLUMNS + " FROM users u WHERE u.id = ?")) {

            statement.setLong(1, userId);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    throw new IllegalArgumentException(
                            "The selected user no longer exists."
                    );
                }

                return readUser(result);
            }
        }
    }

    private Conversation findDirectConversation(
            Connection connection,
            long userId,
            long contactUserId
    ) throws SQLException {

        String sql = "SELECT c.id, c.created_at, c.updated_at, u.full_name AS title "
                + "FROM conversations c "
                + "JOIN conversation_members own "
                + "ON own.conversation_id = c.id AND own.user_id = ? "
                + "JOIN conversation_members other "
                + "ON other.conversation_id = c.id AND other.user_id = ? "
                + "JOIN users u ON u.id = other.user_id "
                + "WHERE (SELECT COUNT(*) FROM conversation_members cm "
                + "WHERE cm.conversation_id = c.id) = 2 "
                + "ORDER BY c.id LIMIT 1";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {

            statement.setLong(1, userId);
            statement.setLong(2, contactUserId);

            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? readConversation(result) : null;
            }
        }
    }

    private void requireMember(
            Connection connection,
            long userId,
            long conversationId
    ) throws SQLException {

        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM conversation_members "
                        + "WHERE conversation_id = ? AND user_id = ?")) {

            statement.setLong(1, conversationId);
            statement.setLong(2, userId);

            try (ResultSet result = statement.executeQuery()) {

                if (!result.next()) {
                    throw new IllegalArgumentException(
                            "You are not a member of this conversation."
                    );
                }
            }
        }
    }

    private static User readUser(ResultSet result) throws SQLException {

        User user = new User();

        user.setId(result.getLong("id"));
        user.setUsername(result.getString("username"));
        user.setFullName(result.getString("full_name"));
        user.setPhoneNumber(result.getString("phone_number"));
        user.setProfilePicture(result.getString("profile_picture"));
        user.setOnline(result.getBoolean("is_online"));
        user.setLastSeen(dateTime(result, "last_seen"));
        user.setCreatedAt(dateTime(result, "created_at"));

        return user;
    }

    private static Conversation readConversation(ResultSet result) throws SQLException {

        Conversation conversation = new Conversation();

        conversation.setId(result.getLong("id"));
        conversation.setCreatedAt(dateTime(result, "created_at"));
        conversation.setUpdatedAt(dateTime(result, "updated_at"));

        String title = result.getString("title");

        conversation.setTitle(
                title == null || title.isBlank()
                        ? "Conversation " + conversation.getId()
                        : title
        );

        return conversation;
    }

    private static Message readMessage(ResultSet result) throws SQLException {

        Message message = new Message();

        message.setId(result.getLong("id"));
        message.setConversationId(result.getLong("conversation_id"));
        message.setSenderId(result.getLong("sender_id"));
        message.setSenderName(result.getString("sender_name"));
        message.setContent(result.getString("content"));
        message.setStatus(MessageStatus.valueOf(result.getString("status")));
        message.setSentAt(dateTime(result, "sent_at"));
        message.setDeliveredAt(dateTime(result, "delivered_at"));
        message.setReadAt(dateTime(result, "read_at"));
        long attachmentId = result.getLong("attachment_id");

        if (!result.wasNull()) {
            Attachment attachment = new Attachment();
            attachment.setId(attachmentId);
            attachment.setMessageId(message.getId());
            attachment.setFileName(result.getString("file_name"));
            attachment.setFilePath(result.getString("file_path"));
            attachment.setStoredName(
                    java.nio.file.Path.of(attachment.getFilePath())
                            .getFileName()
                            .toString()
            );
            attachment.setFileType(
                    FileType.valueOf(result.getString("file_type"))
            );
            attachment.setMimeType(result.getString("mime_type"));

            long fileSize = result.getLong("file_size");
            attachment.setFileSize(result.wasNull() ? null : fileSize);

            attachment.setUploadedAt(dateTime(result, "uploaded_at"));

            message.setAttachment(attachment);
        }
        return message;
    }

    private static LocalDateTime dateTime(
            ResultSet result,
            String column
    ) throws SQLException {

        Timestamp timestamp = result.getTimestamp(column);

        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private static long generatedId(PreparedStatement statement) throws SQLException {

        try (ResultSet keys = statement.getGeneratedKeys()) {

            if (!keys.next()) {
                throw new SQLException(
                        "The database did not return the created record ID."
                );
            }

            return keys.getLong(1);
        }
    }

    private static void rollback(Connection connection, Exception original) {

        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            original.addSuppressed(rollbackError);
        }
    }

    private static void requireId(long id) {

        if (id <= 0) {
            throw new IllegalArgumentException(
                    "Select a valid user or conversation."
            );
        }
    }

    private static String requiredText(
            String text,
            String label,
            int maxLength
    ) {

        String trimmed = text == null ? "" : text.trim();

        if (trimmed.isEmpty() || trimmed.length() > maxLength) {
            throw new IllegalArgumentException(
                    label + " must contain 1 to " + maxLength + " characters."
            );
        }

        return trimmed;
    }
}
