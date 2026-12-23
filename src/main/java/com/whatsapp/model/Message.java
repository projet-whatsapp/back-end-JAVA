package com.whatsapp.model;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class Message {
    private long id;
    private long conversationId;
    private long senderId;
    private String senderName;
    private String content;
    private boolean deleted;

    public void redact() {
        deleted = true;
        content = null;
        attachment = null;
        attachmentId = null;
        durationMs = null;
        mimeType = null;
        fileSize = null;
        messageType = "TEXT";
    }
    private MessageStatus status;
    private LocalDateTime sentAt;
    private LocalDateTime deliveredAt;
    private LocalDateTime readAt;

    // Media attachment
    private Attachment attachment;
    // --- Voice messages (SCRUM-20). "TEXT" for ordinary text messages. ---
    /** "TEXT" or "VOICE". */
    private String messageType = "TEXT";
    private Long attachmentId;
    private Long durationMs;
    private Long fileSize;
    private String mimeType;

    public boolean isVoice() {
        return "VOICE".equals(messageType) && attachmentId != null;
    }
}