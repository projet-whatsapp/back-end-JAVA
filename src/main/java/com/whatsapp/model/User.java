
package com.whatsapp.model;

import java.time.LocalDateTime;

public class User {

package com.whatsapp.model;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Public user information. Passwords are deliberately not part of this model. */
@Getter
@Setter
@NoArgsConstructor
public class User {
    private long id;
    private String username;
    private String fullName;
    private String phoneNumber;
    private String password;
    private String profilePicture;
    private boolean isOnline;
    private LocalDateTime lastSeen;
    private LocalDateTime createdAt;

    // Constructeur vide
    public User() {
    }

    // Constructeur sans photo
    public User(String username, String fullName,
                String phoneNumber, String password) {

        this(username, fullName, phoneNumber, password, null);
    }

    // Constructeur avec photo de profil
    public User(String username, String fullName,
                String phoneNumber, String password,
                String profilePicture) {

        this.username = username;
        this.fullName = fullName;
        this.phoneNumber = phoneNumber;
        this.password = password;
        this.profilePicture = profilePicture;
        this.isOnline = false;
    }

    // Getters et Setters

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public void setPhoneNumber(String phoneNumber) {
        this.phoneNumber = phoneNumber;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getProfilePicture() {
        return profilePicture;
    }

    public void setProfilePicture(String profilePicture) {
        this.profilePicture = profilePicture;
    }

    public boolean isOnline() {
        return isOnline;
    }

    public void setOnline(boolean online) {
        this.isOnline = online;
    }

    public LocalDateTime getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(LocalDateTime lastSeen) {
        this.lastSeen = lastSeen;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    @Override
    public String toString() {
        return "User{" +
                "id=" + id +
                ", username='" + username + '\'' +
                ", fullName='" + fullName + '\'' +
                ", phoneNumber='" + phoneNumber + '\'' +
                ", profilePicture='" + profilePicture + '\'' +
                ", isOnline=" + isOnline +
                '}';
    }
}
