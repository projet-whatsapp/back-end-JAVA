package com.whatsapp.model;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class Contact {
    private long id;
    private long userId;
    private long contactUserId;
    private LocalDateTime createdAt;
}
