package com.whatsapp.model;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** User account data shared by the client protocol and server-side DAO. */
@Getter
@Setter
public class User {
    private long id;
    private String username;
    private String fullName;
    private String phoneNumber;
    private String password;
    private String profilePicture;
    private boolean online;
    private LocalDateTime lastSeen;
    private LocalDateTime createdAt;

    public User() {
    }

    public User(String username, String fullName, String phoneNumber, String password) {
        this(username, fullName, phoneNumber, password, null);
    }

    public User(String username, String fullName, String phoneNumber, String password, String profilePicture) {
        this.username = username;
        this.fullName = fullName;
        this.phoneNumber = phoneNumber;
        this.password = password;
        this.profilePicture = profilePicture;
        this.online = false;
    }

    @Override
    public String toString() {
        return "User{" +
                "id=" + id +
                ", username='" + username + '\'' +
                ", fullName='" + fullName + '\'' +
                ", phoneNumber='" + phoneNumber + '\'' +
                ", profilePicture='" + profilePicture + '\'' +
                ", online=" + online +
                '}';
    }
}
