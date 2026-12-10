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
    private String profilePicture;
    private boolean online;
    private LocalDateTime lastSeen;
    private LocalDateTime createdAt;
}
