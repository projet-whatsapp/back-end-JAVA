package com.whatsapp.repository;

import com.whatsapp.database.DatabaseConnection;
import com.whatsapp.model.User;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Table conversations : ce qui n'existe pas encore dans ChatRepository. */
public class ConversationRepository {

    private final ChatRepository.ConnectionProvider connections;

    public ConversationRepository() {
        this(new DatabaseConnection()::openConnection);
    }

    public ConversationRepository(ChatRepository.ConnectionProvider connections) {
        this.connections = Objects.requireNonNull(connections);
    }

    /** Diagramme : getParticipants(). Reserve aux membres de la conversation. */
    public List<User> getParticipants(long userId, long conversationId) throws SQLException {
        ConversationMemberRepository.requireId(userId);
        ConversationMemberRepository.requireId(conversationId);
        try (Connection connection = connections.open()) {
            ConversationMemberRepository.requireMember(connection, userId, conversationId);
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT u.id, u.username, u.full_name, u.phone_number, u.profile_picture, "
                            + "u.is_online, u.last_seen, u.created_at "
                            + "FROM conversation_members cm JOIN users u ON u.id = cm.user_id "
                            + "WHERE cm.conversation_id = ? ORDER BY u.full_name, u.id")) {
                statement.setLong(1, conversationId);
                try (ResultSet result = statement.executeQuery()) {
                    List<User> users = new ArrayList<>();
                    while (result.next()) {
                        users.add(readUser(result));
                    }
                    return users;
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

    private static LocalDateTime dateTime(ResultSet result, String column) throws SQLException {
        Timestamp timestamp = result.getTimestamp(column);
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}