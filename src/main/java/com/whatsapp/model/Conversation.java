package com.whatsapp.model;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class Conversation {
    private long id;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** Group name, or the other member’s display name for a direct chat. */
    private String title;
    private boolean group;
    private String description;
    private Long adminId;
    private String avatar;
    private java.util.List<User> participants = java.util.List.of();
    private Message latest;
    private int unread;
}
