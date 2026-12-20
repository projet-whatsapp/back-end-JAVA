
package com.whatsapp.server;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MediaTransferServer implements AutoCloseable {

    private static final int MAX_FILE_SIZE = 100 * 1024 * 1024;

    private static final Set<String> ALLOWED_TYPES =
            Set.of("IMAGE", "VIDEO", "FILE");

    private final int port;
    private final Path storageDirectory;
    private final ExecutorService executor =
            Executors.newVirtualThreadPerTaskExecutor();

    private volatile ServerSocket serverSocket;
    private volatile boolean running;

    public MediaTransferServer(int port, Path storageDirectory) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port.");
        }

        this.port = port;
        this.storageDirectory =
                storageDirectory.toAbsolutePath().normalize();
    }

    public synchronized void start() throws IOException {
        if (running || serverSocket != null) {
            throw new IllegalStateException("Media server already started.");
        }

        Files.createDirectories(storageDirectory);

        ServerSocket listener = new ServerSocket(
                port, 50, InetAddress.getLoopbackAddress()
        );

        serverSocket = listener;
        running = true;

        System.out.println(
                "Media server listening on port " + listener.getLocalPort()
        );

        executor.submit(() -> {
            while (running) {
                try {
                    Socket client = listener.accept();
                    executor.submit(() -> handleUpload(client));
                } catch (IOException exception) {
                    if (running) {
                        System.err.println(
                                "Media connection failed: " + exception.getMessage()
                        );
                    }
                }
            }
        });
    }

    private void handleUpload(Socket client) {
        Path destination = null;

        try (client;
             DataInputStream input =
                     new DataInputStream(client.getInputStream());
             DataOutputStream output =
                     new DataOutputStream(client.getOutputStream())) {

            client.setSoTimeout(30_000);

            String firstCommand = input.readUTF();

            if ("DOWNLOAD".equals(firstCommand)) {
                String storedName = input.readUTF();

                if (!storedName.matches("[a-fA-F0-9-]+\\.[a-zA-Z0-9]+")) {
                    throw new IOException("Invalid stored file name.");
                }

                Path file = storageDirectory.resolve(storedName).normalize();

                if (!file.startsWith(storageDirectory) || !Files.isRegularFile(file)) {
                    throw new IOException("File not found.");
                }

                long size = Files.size(file);

                if (size <= 0 || size > MAX_FILE_SIZE) {
                    throw new IOException("Invalid file size.");
                }

                output.writeUTF("SUCCESS");
                output.writeLong(size);

                try (var fileInput = Files.newInputStream(file)) {
                    fileInput.transferTo(output);
                }

                output.flush();
                return;
            }

            String fileName = firstCommand;
            String fileType = input.readUTF();
            long fileSize = input.readLong();

            if (!ALLOWED_TYPES.contains(fileType)) {
                throw new IOException("Unsupported file type.");
            }

            if (fileSize <= 0 || fileSize > MAX_FILE_SIZE) {
                throw new IOException("Invalid file size.");
            }

            String safeName = Path.of(fileName)
                    .getFileName()
                    .toString()
                    .replaceAll("[^a-zA-Z0-9._-]", "_");

            if (safeName.isBlank()) {
                throw new IOException("Invalid file name.");
            }

            String extension = "";
            int dot = safeName.lastIndexOf('.');
            if (dot >= 0) {
                extension = safeName.substring(dot);
            }

            String storedName = UUID.randomUUID() + extension;

            destination = storageDirectory.resolve(storedName);

            try (var fileOutput = Files.newOutputStream(destination)) {
                byte[] buffer = new byte[8192];
                long remaining = fileSize;

                while (remaining > 0) {
                    int count = input.read(
                            buffer, 0,
                            (int) Math.min(buffer.length, remaining)
                    );

                    if (count == -1) {
                        throw new IOException("Incomplete file transfer.");
                    }

                    fileOutput.write(buffer, 0, count);
                    remaining -= count;
                }
            }

            output.writeUTF("SUCCESS");
            output.writeUTF(storedName);
            output.flush();

            System.out.println(
                    "Received " + safeName + " (" + fileSize + " bytes)"
            );

        } catch (IOException | RuntimeException exception) {
            if (destination != null) {
                try {
                    Files.deleteIfExists(destination);
                } catch (IOException ignored) {
                }
            }

            System.err.println("Upload failed: " + exception.getMessage());
        }
    }

    public int getPort() {
        ServerSocket listener = serverSocket;
        return listener == null ? port : listener.getLocalPort();
    }

    @Override
    public synchronized void close() {
        running = false;

        try {
            if (serverSocket != null) {
                serverSocket.close();
                serverSocket = null;
            }
        } catch (IOException ignored) {
        }

        executor.shutdownNow();
    }
}
