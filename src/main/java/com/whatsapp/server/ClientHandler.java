
package com.whatsapp.server;

import com.whatsapp.protocol.ChatProtocol;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public class ClientHandler implements Runnable {

    private final Socket socket;

    private final ClientManager clientManager;

    private final UUID clientId = UUID.randomUUID();

    private BufferedReader input;

    private PrintWriter output;

    private final Object writeLock = new Object();

    public ClientHandler(Socket socket, ClientManager clientManager) {

        this.socket = socket;
        this.clientManager = clientManager;
    }

    public UUID getClientId() {
        return clientId;
    }

    @Override
    public void run() {

        try {

            input = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)
            );

            synchronized (writeLock) {
                output = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
                // Register while holding the write lock: broadcasts wait until the greeting is sent.
                if (!clientManager.addClient(this)) {
                    return;
                }
                sendMessage("CONNECTED|" + clientId);
            }

            String message;

            // Lire les messages du client
            while ((message = input.readLine()) != null) {

                System.out.println(
                        "Received from " + clientId + ": " + message
                );

                if (message.equalsIgnoreCase("PING")) {

                    sendMessage("PONG");

                } else if (message.equalsIgnoreCase("QUIT")) {

                    sendMessage("BYE");
                    break;

                } else if (message.startsWith("MESSAGE|")) {

                    String text = message.substring("MESSAGE|".length());
                    try {
                        ChatProtocol.validateMessage(text);
                        // Include the sender: the returned message confirms the server received it.
                        clientManager.broadcast("MESSAGE|" + clientId + "|" + text);
                    } catch (IllegalArgumentException e) {
                        sendMessage("ERROR|" + e.getMessage());
                    }

                } else {

                    sendMessage("UNKNOWN_COMMAND");
                }
            }

        } catch (IOException e) {

            System.out.println(
                    "Client disconnected: " + clientId
            );

        } finally {

            // Retirer le client de la liste
            clientManager.removeClient(this);

            close();

            System.out.println(
                    "Connection closed: " + clientId
            );
        }
    }

    public void sendMessage(String message) {

        synchronized (writeLock) {

            if (output != null) {
                output.println(message);
                if (output.checkError()) {
                    close();
                }
            }
        }
    }

    public void close() {
        try {
            socket.close();
        } catch (IOException e) {
            System.err.println(e.getMessage());
        }
    }
}
