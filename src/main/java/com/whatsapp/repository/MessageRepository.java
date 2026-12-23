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

    public record Deletion(long conversationId, java.util.Set<Long> recipients) {}

    public Deletion deleteMessage(long actor, long messageId, Long expectedChat, boolean everyone) throws SQLException {
        ConversationMemberRepository.requireId(actor);
        ConversationMemberRepository.requireId(messageId);
        try (Connection db = connections.open()) {
            db.setAutoCommit(false);
            try {
                long chat;
                try (var s = db.prepareStatement("SELECT conversation_id,sender_id FROM messages WHERE id=? FOR UPDATE")) {
                    s.setLong(1, messageId);
                    try (var rs = s.executeQuery()) {
                        if (!rs.next() || everyone && rs.getLong(2) != actor)
                            throw new IllegalArgumentException("Message unavailable or permission denied.");
                        chat = rs.getLong(1);
                    }
                }
                if (expectedChat != null && expectedChat != chat)
                    throw new IllegalArgumentException("Message does not belong to this conversation.");
                var recipients = new java.util.HashSet<Long>();
                try (var s = db.prepareStatement("SELECT user_id FROM conversation_members WHERE conversation_id=? FOR UPDATE")) {
                    s.setLong(1, chat);
                    try (var rs = s.executeQuery()) { while (rs.next()) recipients.add(rs.getLong(1)); }
                }
                if (!recipients.contains(actor)) throw new IllegalArgumentException("You are not a member.");
                if (everyone) {
                    for (String sql : java.util.List.of(
                            "INSERT INTO deleted_messages(message_id) VALUES (?) ON DUPLICATE KEY UPDATE message_id=message_id",
                            "UPDATE messages SET content=NULL WHERE id=?",
                            "DELETE FROM attachments WHERE message_id=?")) {
                        try (var s = db.prepareStatement(sql)) {
                            s.setLong(1, messageId);
                            s.executeUpdate();
                        }
                    }
                } else {
                    try (var s = db.prepareStatement("""
                            INSERT INTO hidden_messages(user_id,message_id) VALUES (?,?)
                            ON DUPLICATE KEY UPDATE message_id=message_id
                            """)) {
                        s.setLong(1, actor);
                        s.setLong(2, messageId);
                        s.executeUpdate();
                    }
                }
                db.commit();
                return new Deletion(chat, everyone ? recipients : java.util.Set.of(actor));
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        }
    }
}