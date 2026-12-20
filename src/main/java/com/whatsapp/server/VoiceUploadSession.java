package com.whatsapp.server;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** State of one in-progress upload. Only used by the ClientHandler thread that owns it. */
final class VoiceUploadSession {

    private final String uploadId = UUID.randomUUID().toString();
    private final long userId;
    private final long conversationId;
    private final long totalSize;
    private final Path tempFile;
    private final OutputStream out;

    private long nextIndex;
    private long received;

    VoiceUploadSession(long userId, long conversationId, long totalSize, Path tempFile)
            throws IOException {

        this.userId = userId;
        this.conversationId = conversationId;
        this.totalSize = totalSize;
        this.tempFile = tempFile;
        this.out = new BufferedOutputStream(Files.newOutputStream(tempFile));
    }

    String uploadId() { return uploadId; }
    long userId() { return userId; }
    long conversationId() { return conversationId; }
    Path tempFile() { return tempFile; }
    long received() { return received; }
    boolean isComplete() { return received == totalSize; }

    /** Chunks must arrive in order and must never exceed the announced size. */
    void append(long index, byte[] data) throws IOException {

        if (index != nextIndex) {
            throw new IllegalArgumentException("Unexpected chunk order.");
        }

        if (data.length == 0 || data.length > VoiceStorageService.UPLOAD_CHUNK_BYTES) {
            throw new IllegalArgumentException("Invalid chunk size.");
        }

        if (received + data.length > totalSize) {
            throw new IllegalArgumentException("The upload exceeds the announced size.");
        }

        out.write(data);
        received += data.length;
        nextIndex++;
    }

    void close() {
        try {
            out.close();
        } catch (IOException ignored) {
        }
    }

    /** Closes the stream and deletes the partial file. */
    void discard() {
        close();
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException ignored) {
        }
    }
}