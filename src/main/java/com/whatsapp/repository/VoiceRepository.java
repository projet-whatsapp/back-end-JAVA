package com.whatsapp.repository;

import com.whatsapp.database.DatabaseConnection;
import com.whatsapp.model.Message;
import com.whatsapp.model.MessageStatus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Voice messages: atomic save (message + attachment), history enrichment and
 * authorised file lookup. Uses the existing "attachments" table AS IS (no new column).
 * The duration is derived from file_size (16 kHz, 16-bit, mono PCM WAV, 44-byte header).
 */
public class VoiceRepository {

    /** Location and metadata of a stored voice file. */
    public record VoiceFile(String filePath, long fileSize, String mimeType) { }

    private static final int WAV_HEADER_BYTES = 44;
    private static final long BYTES_PER_SECOND = 16_000L * 2L; // 16 kHz * 16 bits * mono

    private static final String VOICE_SELECT =
            "SELECT m.id, m.conversation_id, m.sender_id, m.content, m.status, "
                    + "m.sent_at, m.delivered_at, m.read_at, u.full_name AS sender_name, "
                    + "a.id AS attachment_id, a.file_size, a.mime_type "
                    + "FROM messages m "
                    + "JOIN users u ON u.id = m.sender_id "
                    + "LEFT JOIN attachments a ON a.message_id = m.id AND a.file_type = 'AUDIO' ";

    private final ChatRepository.ConnectionProvider connections;

    public VoiceRepository() {
        this(new DatabaseConnection()::openConnection);
    }

    public VoiceRepository(ChatRepository.ConnectionProvider connections) {
        this.connections = Objects.requireNonNull(connections);
    }

    /** Duration in ms of a 16 kHz / 16-bit / mono WAV file of the given size. */
    public static long durationFromSize(long fileSize) {
        long data = Math.max(0, fileSize - WAV_HEADER_BYTES);
        return data * 1000L / BYTES_PER_SECOND;
    }

    /**
     * Inserts the message (content NULL) and its AUDIO attachment in ONE transaction,
     * so a failure never leaves an empty voice message in the history.
     */
    public Message saveVoiceMessage(
            long userId,
            long conversationId,
            String fileName,
            String relativePath,
            String mimeType,
            long fileSize
    ) throws SQLException {

        ConversationMemberRepository.requireId(userId);
        ConversationMemberRepository.requireId(conversationId);

        try (Connection connection = connections.open()) {

            connection.setAutoCommit(false);

            try {
                ConversationMemberRepository.requireMember(connection, userId, conversationId);

                long messageId;

                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO messages (conversation_id, sender_id, content, status) "
                                + "VALUES (?, ?, NULL, 'SENT')",
                        Statement.RETURN_GENERATED_KEYS)) {

                    statement.setLong(1, conversationId);
                    statement.setLong(2, userId);
                    statement.executeUpdate();
                    messageId = generatedId(statement);
                }

                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO attachments "
                                + "(message_id, file_name, file_path, file_type, mime_type, file_size) "
                                + "VALUES (?, ?, ?, 'AUDIO', ?, ?)")) {

                    statement.setLong(1, messageId);
                    statement.setString(2, fileName);
                    statement.setString(3, relativePath);
                    statement.setString(4, mimeType);
                    statement.setLong(5, fileSize);
                    statement.executeUpdate();
                }

                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE conversations SET updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                    statement.setLong(1, conversationId);
                    statement.executeUpdate();
                }

                Message message;

                try (PreparedStatement statement = connection.prepareStatement(
                        VOICE_SELECT + "WHERE m.id = ?")) {

                    statement.setLong(1, messageId);

                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            throw new SQLException("The saved voice message could not be retrieved.");
                        }
                        message = readVoiceMessage(result);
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
     * Adds voice information to messages already loaded by ChatRepository.listMessages
     * (which has already checked membership). One query for the whole list.
     */
    public void enrichVoiceInfo(List<Message> messages) throws SQLException {

        if (messages == null || messages.isEmpty()) return;

        Map<Long, Message> byId = new HashMap<>();
        StringBuilder placeholders = new StringBuilder();

        for (Message message : messages) {
            if (byId.put(message.getId(), message) == null) {
                if (!placeholders.isEmpty()) placeholders.append(',');
                placeholders.append('?');
            }
        }

        String sql = "SELECT message_id, id, file_size, mime_type "
                + "FROM attachments WHERE file_type = 'AUDIO' AND message_id IN ("
                + placeholders + ")";

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {

            int index = 1;
            for (Long id : byId.keySet()) {
                statement.setLong(index++, id);
            }

            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Message message = byId.get(result.getLong("message_id"));
                    if (message == null) continue;

                    long size = result.getLong("file_size");

                    message.setMessageType("VOICE");
                    message.setAttachmentId(result.getLong("id"));
                    message.setFileSize(size);
                    message.setDurationMs(durationFromSize(size));
                    message.setMimeType(result.getString("mime_type"));
                }
            }
        }
    }

    /**
     * Authorisation point for downloads: the attachment must be AUDIO and the
     * user must belong to the conversation of its message. Both failures return the
     * SAME error so a stranger cannot probe which attachment ids exist.
     */
    public VoiceFile findForDownload(long userId, long attachmentId) throws SQLException {

        ConversationMemberRepository.requireId(userId);
        ConversationMemberRepository.requireId(attachmentId);

        try (Connection connection = connections.open()) {

            long conversationId;
            VoiceFile file;

            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT a.file_path, a.file_size, a.mime_type, m.conversation_id "
                            + "FROM attachments a JOIN messages m ON m.id = a.message_id "
                            + "WHERE a.id = ? AND a.file_type = 'AUDIO'")) {

                statement.setLong(1, attachmentId);

                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new IllegalArgumentException("Voice message not found.");
                    }
                    conversationId = result.getLong("conversation_id");
                    file = new VoiceFile(
                            result.getString("file_path"),
                            result.getLong("file_size"),
                            result.getString("mime_type"));
                }
            }

            try {
                ConversationMemberRepository.requireMember(connection, userId, conversationId);
            } catch (IllegalArgumentException notMember) {
                throw new IllegalArgumentException("Voice message not found.");
            }

            return file;
        }
    }

    /** Path of the audio file of a message sent by this user, or null (used before DELETE_MESSAGE). */
    public String findOwnVoicePath(long userId, long messageId) throws SQLException {

        ConversationMemberRepository.requireId(userId);
        ConversationMemberRepository.requireId(messageId);

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT a.file_path FROM attachments a "
                             + "JOIN messages m ON m.id = a.message_id "
                             + "WHERE m.id = ? AND m.sender_id = ? AND a.file_type = 'AUDIO' LIMIT 1")) {

            statement.setLong(1, messageId);
            statement.setLong(2, userId);

            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Message readVoiceMessage(ResultSet result) throws SQLException {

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
            long size = result.getLong("file_size");

            message.setMessageType("VOICE");
            message.setAttachmentId(attachmentId);
            message.setFileSize(size);
            message.setDurationMs(durationFromSize(size));
            message.setMimeType(result.getString("mime_type"));
        }

        return message;
    }

    private static LocalDateTime dateTime(ResultSet result, String column) throws SQLException {
        Timestamp timestamp = result.getTimestamp(column);
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private static long generatedId(PreparedStatement statement) throws SQLException {
        try (ResultSet keys = statement.getGeneratedKeys()) {
            if (!keys.next()) {
                throw new SQLException("The database did not return the created record ID.");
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
}