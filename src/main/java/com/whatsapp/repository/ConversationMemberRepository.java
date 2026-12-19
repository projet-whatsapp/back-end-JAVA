package com.whatsapp.repository;

import com.whatsapp.database.DatabaseConnection;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/** Table conversation_members : rejoindre / quitter une conversation. */
public class ConversationMemberRepository {

    private final ChatRepository.ConnectionProvider connections;

    public ConversationMemberRepository() {
        this(new DatabaseConnection()::openConnection);
    }

    public ConversationMemberRepository(ChatRepository.ConnectionProvider connections) {
        this.connections = Objects.requireNonNull(connections);
    }

    /** Diagramme : joinConversation(). Sans erreur si deja membre (cle primaire composee). */
    public void joinConversation(long conversationId, long userId) throws SQLException {
        requireId(conversationId);
        requireId(userId);
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO conversation_members (conversation_id, user_id) VALUES (?, ?) "
                             + "ON DUPLICATE KEY UPDATE user_id = user_id")) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            statement.executeUpdate();
        }
    }

    /** Diagramme : leaveConversation(). */
    public void leaveConversation(long conversationId, long userId) throws SQLException {
        requireId(conversationId);
        requireId(userId);
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM conversation_members WHERE conversation_id = ? AND user_id = ?")) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            statement.executeUpdate();
        }
    }

    /** Petit outil partage par tes 2 autres classes (celui de ChatRepository est prive). */
    static void requireMember(Connection connection, long userId, long conversationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM conversation_members WHERE conversation_id = ? AND user_id = ?")) {
            statement.setLong(1, conversationId);
            statement.setLong(2, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new IllegalArgumentException("You are not a member of this conversation.");
                }
            }
        }
    }

    static void requireId(long id) {
        if (id <= 0) {
            throw new IllegalArgumentException("Select a valid user or conversation.");
        }
    }
}