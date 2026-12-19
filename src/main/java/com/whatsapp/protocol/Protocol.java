package com.whatsapp.protocol;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;

import java.io.BufferedReader;
import java.io.IOException;
import java.time.LocalDateTime;

/** UTF-8 JSON frames, one per line. JSON escapes newlines within message content. */
public final class Protocol {
    public static final int MAX_REQUEST_LENGTH = 65_536;
    public static final int MAX_RESPONSE_LENGTH = 16_777_216;
    public static final Gson JSON = new GsonBuilder()
            .registerTypeAdapter(LocalDateTime.class,
                    (JsonSerializer<LocalDateTime>) (value, type, context) -> new JsonPrimitive(value.toString()))
            .registerTypeAdapter(LocalDateTime.class,
                    (JsonDeserializer<LocalDateTime>) (value, type, context) -> LocalDateTime.parse(value.getAsString()))
            .create();

    private Protocol() { }

    public record Envelope(String requestId, String type, JsonElement payload, boolean success, String error) {
        public static Envelope request(String id, String type, Object payload) {
            return new Envelope(id, type, JSON.toJsonTree(payload), true, null);
        }
        public static Envelope response(Envelope request, Object payload) {
            return new Envelope(request.requestId(), request.type(), JSON.toJsonTree(payload), true, null);
        }
        public static Envelope failure(Envelope request, String message) {
            return new Envelope(request.requestId(), request.type(), JsonNull.INSTANCE, false, message);
        }
        public static Envelope event(String type, Object payload) {
            return new Envelope(null, type, JSON.toJsonTree(payload), true, null);
        }
    }

    /** Reject oversized frames before allocating an unbounded string. */
    public static String readFrame(BufferedReader reader, int limit) throws IOException {
        StringBuilder frame = new StringBuilder();
        int character;
        while ((character = reader.read()) != -1) {
            if (character == '\n') {
                if (!frame.isEmpty() && frame.charAt(frame.length() - 1) == '\r') {
                    frame.setLength(frame.length() - 1);
                }
                return frame.toString();
            }
            if (frame.length() >= limit) {
                throw new IOException("Socket frame exceeds the allowed size.");
            }
            frame.append((char) character);
        }
        if (!frame.isEmpty()) {
            throw new IOException("Connection closed before a complete frame was received.");
        }
        return null;
    }

    public static String setting(String property, String environment, String fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) { value = System.getenv(environment); }
        return value == null || value.isBlank() ? fallback : value;
    }
}
