package com.whatsapp.model;

import java.time.LocalDateTime;

/** Message de groupe (table group_messages), indépendant de Message (privé). */
public class GroupMessage {
    private long id;
    private long groupId;
    private long senderId;
    private String senderName;
    private String content;
    private LocalDateTime sentAt;

    public GroupMessage() {
    }

    public GroupMessage(long id, long groupId, long senderId, String senderName,
                        String content, LocalDateTime sentAt) {
        this.id = id;
        this.groupId = groupId;
        this.senderId = senderId;
        this.senderName = senderName;
        this.content = content;
        this.sentAt = sentAt;
    }

    public long getId() { return id; }
    public void setId(long id) { this.id = id; }

    public long getGroupId() { return groupId; }
    public void setGroupId(long groupId) { this.groupId = groupId; }

    public long getSenderId() { return senderId; }
    public void setSenderId(long senderId) { this.senderId = senderId; }

    public String getSenderName() { return senderName; }
    public void setSenderName(String senderName) { this.senderName = senderName; }

    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }

    public LocalDateTime getSentAt() { return sentAt; }
    public void setSentAt(LocalDateTime sentAt) { this.sentAt = sentAt; }
}