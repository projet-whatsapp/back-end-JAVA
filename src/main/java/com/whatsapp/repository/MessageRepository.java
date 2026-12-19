package com.whatsapp.repository;

import com.whatsapp.database.DatabaseConnection;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;

/** Table messages : statuts et suppression (l'envoi et la lecture sont deja dans ChatRepository). */
public class MessageRepository {

    private final ChatRepository.ConnectionProvider connections;

    public MessageRepository() {
        this(new DatabaseConnection()::openConnection);
    }

    public MessageRepository(ChatRepository.ConnectionProvider connections) {
        this.connections = Objects.requireNonNull(connections);
    }

    /** Diagramme : Message.deliver(). SENT -> DELIVERED pour les messages des autres. */
    public int markDelivered(long userId, long conversationId) throws SQLException {
        ConversationMemberRepository.requireId(userId);
        ConversationMemberRepository.requireId(conversationId);
        try (Connection connection = connections.open()) {
            ConversationMemberRepository.requireMember(connection, userId, conversationId);
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE messages SET status = 'DELIVERED', delivered_at = CURRENT_TIMESTAMP "
                            + "WHERE conversation_id = ? AND sender_id <> ? AND status = 'SENT'")) {
                statement.setLong(1, conversationId);
                statement.setLong(2, userId);
                return statement.executeUpdate();
            }
        }
    }

    /** Diagramme : Message.markAsRead(). Tous les messages non lus des autres passent en READ. */
    public int markAsRead(long userId, long conversationId) throws SQLException {
        ConversationMemberRepository.requireId(userId);
        ConversationMemberRepository.requireId(conversationId);
        try (Connection connection = connections.open()) {
            ConversationMemberRepository.requireMember(connection, userId, conversationId);
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE messages SET status = 'READ', read_at = CURRENT_TIMESTAMP, "
                            + "delivered_at = COALESCE(delivered_at, CURRENT_TIMESTAMP) "
                            + "WHERE conversation_id = ? AND sender_id <> ? AND status <> 'READ'")) {
                statement.setLong(1, conversationId);
                statement.setLong(2, userId);
                return statement.executeUpdate();
            }
        }
    }

    /** Diagramme : Message.delete(). Seul l'expediteur peut supprimer son message. */
    public void deleteMessage(long userId, long messageId) throws SQLException {
        ConversationMemberRepository.requireId(userId);
        ConversationMemberRepository.requireId(messageId);
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM messages WHERE id = ? AND sender_id = ?")) {
            statement.setLong(1, messageId);
            statement.setLong(2, userId);
            if (statement.executeUpdate() == 0) {
                throw new IllegalArgumentException("You can only delete your own messages.");
            }
        }
    }
}