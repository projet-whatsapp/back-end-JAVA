
package com.whatsapp.repository;

import com.whatsapp.database.DatabaseConnection;
import com.whatsapp.model.Attachment;
import com.whatsapp.model.FileType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public class AttachmentRepository {

    private final ChatRepository.ConnectionProvider connections;

    public AttachmentRepository() {
        this(new DatabaseConnection()::openConnection);
    }

    public AttachmentRepository(ChatRepository.ConnectionProvider connections) {
        this.connections = Objects.requireNonNull(connections);
    }

    /**
     * Save an attachment in the database.
     */
    public Attachment save(Attachment attachment) throws SQLException {

        Objects.requireNonNull(attachment, "Attachment cannot be null");

        if (attachment.getMessageId() <= 0) {
            throw new IllegalArgumentException("Invalid message ID.");
        }

        if (attachment.getFileName() == null
                || attachment.getFileName().isBlank()) {
            throw new IllegalArgumentException("File name is required.");
        }

        if (attachment.getFilePath() == null
                || attachment.getFilePath().isBlank()) {
            throw new IllegalArgumentException("File path is required.");
        }

        if (attachment.getFileType() == null) {
            throw new IllegalArgumentException("File type is required.");
        }

        String sql = """
                INSERT INTO attachments
                (message_id, file_name, file_path, file_type,
                 mime_type, file_size)
                VALUES (?, ?, ?, ?, ?, ?)
                """;

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     sql, Statement.RETURN_GENERATED_KEYS)) {

            statement.setLong(1, attachment.getMessageId());
            statement.setString(2, attachment.getFileName());
            statement.setString(3, attachment.getFilePath());
            statement.setString(4, attachment.getFileType().name());
            statement.setString(5, attachment.getMimeType());

            if (attachment.getFileSize() != null) {
                statement.setLong(6, attachment.getFileSize());
            } else {
                statement.setNull(6, java.sql.Types.BIGINT);
            }

            statement.executeUpdate();

            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException(
                            "Unable to retrieve attachment ID."
                    );
                }

                attachment.setId(keys.getLong(1));
            }

            attachment.setUploadedAt(LocalDateTime.now());

            return attachment;
        }
    }

    /**
     * Find an attachment by its ID.
     */
    public Optional<Attachment> findById(long attachmentId)
            throws SQLException {

        if (attachmentId <= 0) {
            throw new IllegalArgumentException("Invalid attachment ID.");
        }

        String sql = "SELECT * FROM attachments WHERE id = ?";

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {

            statement.setLong(1, attachmentId);

            try (ResultSet result = statement.executeQuery()) {

                if (result.next()) {
                    return Optional.of(readAttachment(result));
                }

                return Optional.empty();
            }
        }
    }

    /**
     * Find all attachments belonging to a message.
     */
    public List<Attachment> findByMessageId(long messageId)
            throws SQLException {

        if (messageId <= 0) {
            throw new IllegalArgumentException("Invalid message ID.");
        }

        String sql = """
                SELECT * FROM attachments
                WHERE message_id = ?
                ORDER BY id
                """;

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {

            statement.setLong(1, messageId);

            try (ResultSet result = statement.executeQuery()) {

                List<Attachment> attachments = new ArrayList<>();

                while (result.next()) {
                    attachments.add(readAttachment(result));
                }

                return attachments;
            }
        }
    }

    /**
     * Delete an attachment by its ID.
     */
    public boolean delete(long attachmentId) throws SQLException {

        if (attachmentId <= 0) {
            throw new IllegalArgumentException("Invalid attachment ID.");
        }

        String sql = "DELETE FROM attachments WHERE id = ?";

        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {

            statement.setLong(1, attachmentId);

            return statement.executeUpdate() > 0;
        }
    }

    /**
     * Convert a database row into an Attachment object.
     */
    private Attachment readAttachment(ResultSet result)
            throws SQLException {

        Attachment attachment = new Attachment();

        attachment.setId(result.getLong("id"));
        attachment.setMessageId(result.getLong("message_id"));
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

        attachment.setFileSize(
                result.wasNull() ? null : fileSize
        );

        Timestamp timestamp = result.getTimestamp("uploaded_at");

        attachment.setUploadedAt(
                timestamp == null ? null : timestamp.toLocalDateTime()
        );

        return attachment;
    }
}
