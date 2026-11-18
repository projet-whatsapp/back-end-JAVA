package com.whatsapp.protocol;

/** The socket protocol sends one UTF-8 command per line. */
public final class ChatProtocol {
    public static final int MAX_MESSAGE_LENGTH = 2000;

    private ChatProtocol() {
    }

    public static void validateMessage(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Write a message first.");
        }
        if (text.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Messages must be 2000 characters or fewer.");
        }
        if (text.contains("\n") || text.contains("\r")) {
            throw new IllegalArgumentException("Send one line at a time.");
        }
    }
}
