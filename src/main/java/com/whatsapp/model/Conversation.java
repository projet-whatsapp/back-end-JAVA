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
    /** Display title derived from the other members; not a database column. */
    private String title;
}
