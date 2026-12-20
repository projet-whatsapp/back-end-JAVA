
package com.whatsapp.dao;

import com.whatsapp.database.DatabaseConnection;
import com.whatsapp.model.User;
import org.mindrot.jbcrypt.BCrypt;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

public class UserDAO {

    private DatabaseConnection db;

    public UserDAO() {
        this(new DatabaseConnection());
    }

    public UserDAO(DatabaseConnection db) {
        this.db = db;
    }

    // Vérifier que le numéro contient 8 à 15 chiffres, avec un '+' optionnel
    private boolean isValidPhoneNumber(String phoneNumber) {
        return phoneNumber != null && phoneNumber.matches("^\\+?[0-9]{8,15}$");
    }

    // 1. Ajouter un utilisateur
    public boolean addUser(User user) {

        if (!isValidPhoneNumber(user.getPhoneNumber())) {
            System.out.println("Le numéro doit contenir exactement 10 chiffres !");
            return false;
        }

        if (findByPhoneNumber(user.getPhoneNumber()) != null) {
            System.out.println("Ce numéro de téléphone existe déjà !");
            return false;
        }

        if (user.getUsername() == null || user.getUsername().isBlank()
                || findByUsername(user.getUsername().trim()) != null) {
            System.out.println("Ce nom d'utilisateur est invalide ou déjà utilisé !");
            return false;
        }

        String sql = "INSERT INTO users (username, full_name, phone_number, password, profile_picture, is_online) "
                + "VALUES (?, ?, ?, ?, ?, ?)";

        String hashedPassword = BCrypt.hashpw(
                user.getPassword(),
                BCrypt.gensalt()
        );

        try (Connection con = db.seConnecter()) {

            if (con == null) return false;

            try (PreparedStatement ps = con.prepareStatement(sql)) {

                ps.setString(1, user.getUsername());
                ps.setString(2, user.getFullName());
                ps.setString(3, user.getPhoneNumber());
                ps.setString(4, hashedPassword);
                ps.setString(5, user.getProfilePicture());
                ps.setBoolean(6, user.isOnline());

                return ps.executeUpdate() > 0;
            }

        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    // 2. Rechercher un utilisateur par numéro de téléphone
    public User findByPhoneNumber(String phone) {

        String sql = "SELECT * FROM users WHERE phone_number = ?";

        try (Connection con = db.seConnecter()) {

            if (con == null) return null;

            try (PreparedStatement ps = con.prepareStatement(sql)) {

                ps.setString(1, phone);

                try (ResultSet rs = ps.executeQuery()) {

                    if (rs.next()) {
                        return mapUser(rs);
                    }
                }
            }

        } catch (SQLException e) {
            e.printStackTrace();
        }

        return null;
    }

    /** Rechercher un compte par nom d'utilisateur. */
    public User findByUsername(String username) {
        if (username == null || username.isBlank()) return null;

        String sql = "SELECT * FROM users WHERE username = ?";
        try (Connection con = db.seConnecter()) {
            if (con == null) return null;
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setString(1, username.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return mapUser(rs);
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;
    }

    /** Authentifier avec le numéro de téléphone ou le nom d'utilisateur. */
    public User authenticateByIdentifier(String identifier, String password) {
        if (identifier == null || identifier.isBlank() || password == null || password.isEmpty()) {
            return null;
        }

        String value = identifier.trim();
        User user = value.matches("\\d{10}")
                ? findByPhoneNumber(value)
                : findByUsername(value);

        if (user == null || user.getPassword() == null) return null;
        try {
            return BCrypt.checkpw(password, user.getPassword()) ? user : null;
        } catch (IllegalArgumentException malformedHash) {
            return null;
        }
    }

    // 3. Récupérer tous les utilisateurs
    public List<User> findAll() {

        List<User> users = new ArrayList<>();

        String sql = "SELECT * FROM users";

        try (Connection con = db.seConnecter()) {

            if (con == null) return users;

            try (PreparedStatement ps = con.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {

                while (rs.next()) {
                    users.add(mapUser(rs));
                }
            }

        } catch (SQLException e) {
            e.printStackTrace();
        }

        return users;
    }

    // 5. Modifier les informations du profil
    public boolean updateUser(User user) {

        if (user == null || user.getId() <= 0
                || !isValidPhoneNumber(user.getPhoneNumber())) {
            return false;
        }

        String checkUsername =
                "SELECT id FROM users WHERE username = ? AND id <> ?";

        String checkPhone =
                "SELECT id FROM users WHERE phone_number = ? AND id <> ?";

        String sql = "UPDATE users SET username = ?, full_name = ?, "
                + "phone_number = ?, profile_picture = ? WHERE id = ?";

        try (Connection con = db.seConnecter()) {

            if (con == null) return false;

            // Vérifier si le username est déjà utilisé
            try (PreparedStatement ps = con.prepareStatement(checkUsername)) {
                ps.setString(1, user.getUsername());
                ps.setLong(2, user.getId());

                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return false;
                }
            }

            // Vérifier si le numéro existe déjà
            try (PreparedStatement ps = con.prepareStatement(checkPhone)) {
                ps.setString(1, user.getPhoneNumber());
                ps.setLong(2, user.getId());

                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return false;
                }
            }

            // Effectuer la modification
            try (PreparedStatement ps = con.prepareStatement(sql)) {

                ps.setString(1, user.getUsername());
                ps.setString(2, user.getFullName());
                ps.setString(3, user.getPhoneNumber());
                ps.setString(4, user.getProfilePicture());
                ps.setLong(5, user.getId());

                return ps.executeUpdate() > 0;
            }

        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    // 6. Supprimer un utilisateur
    public boolean deleteUser(long id) {

        String sql = "DELETE FROM users WHERE id = ?";

        try (Connection con = db.seConnecter()) {

            if (con == null) return false;

            try (PreparedStatement ps = con.prepareStatement(sql)) {

                ps.setLong(1, id);

                return ps.executeUpdate() > 0;
            }

        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    // 7. Convertir ResultSet en objet User
    private User mapUser(ResultSet rs) throws SQLException {

        User user = new User();

        user.setId(rs.getLong("id"));
        user.setUsername(rs.getString("username"));
        user.setFullName(rs.getString("full_name"));
        user.setPhoneNumber(rs.getString("phone_number"));
        user.setPassword(rs.getString("password"));
        user.setProfilePicture(rs.getString("profile_picture"));
        user.setOnline(rs.getBoolean("is_online"));

        Timestamp lastSeen = rs.getTimestamp("last_seen");

        if (lastSeen != null) {
            user.setLastSeen(lastSeen.toLocalDateTime());
        }

        Timestamp createdAt = rs.getTimestamp("created_at");

        if (createdAt != null) {
            user.setCreatedAt(createdAt.toLocalDateTime());
        }

        return user;
    }

    // 8. Modifier le statut en ligne / hors ligne
    public boolean updateUserStatus(long id, boolean isOnline) {

        String sql;

        if (isOnline) {
            sql = "UPDATE users SET is_online = TRUE WHERE id = ?";
        } else {
            sql = "UPDATE users SET is_online = FALSE, "
                    + "last_seen = CURRENT_TIMESTAMP WHERE id = ?";
        }

        try (Connection con = db.seConnecter()) {

            if (con == null) return false;

            try (PreparedStatement ps = con.prepareStatement(sql)) {

                ps.setLong(1, id);

                return ps.executeUpdate() > 0;
            }

        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    // 9. Authentifier un utilisateur par numéro de téléphone
    public User authenticate(String phone, String password) {

        if (!isValidPhoneNumber(phone)
                || password == null
                || password.isEmpty()) {
            return null;
        }

        User user = findByPhoneNumber(phone);

        if (user == null) {
            return null;
        }

        if (BCrypt.checkpw(password, user.getPassword())) {
            return user;
        }

        return null;
    }

    // 10. Authentifier un utilisateur par numéro ou par nom d'utilisateur
    public User authenticateByIdentifier(String identifier, String password) {

        if (identifier == null || identifier.trim().isEmpty()
                || password == null || password.isEmpty()) {
            return null;
        }

        String lookup = identifier.trim();
        User user = findByPhoneNumber(lookup);
        if (user == null) {
            user = findByUsername(lookup);
        }

        if (user == null) {
            return null;
        }

        if (BCrypt.checkpw(password, user.getPassword())) {
            return user;
        }

        return null;
    }
}
