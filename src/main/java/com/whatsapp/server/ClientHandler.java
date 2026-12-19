
package com.whatsapp.server;

import com.whatsapp.dao.UserDAO;
import com.whatsapp.model.User;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

public class ClientHandler implements Runnable {

    private final Socket socket;
    private final ClientManager clientManager;
    private final UUID clientId = UUID.randomUUID();

    private BufferedReader input;
    private PrintWriter output;

    private final Object writeLock = new Object();

    private final UserDAO userDAO = new UserDAO();

    private User authenticatedUser;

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
                    new InputStreamReader(socket.getInputStream())
            );

            output = new PrintWriter(
                    socket.getOutputStream(), true
            );

            sendMessage("CONNECTED|" + clientId);

            String message;

            while ((message = input.readLine()) != null) {

                System.out.println(
                        "Received from " + clientId + ": " + message
                );

                String[] parts = message.split("\\|", 3);

                String command = parts[0];

                switch (command.toUpperCase()) {

                    case "PING":
                        sendMessage("PONG");
                        break;

                    case "LOGIN":
                        handleLogin(parts);
                        break;

                    case "QUIT":
                        sendMessage("BYE");
                        return;

                    default:
                        sendMessage("UNKNOWN_COMMAND");
                        break;
                }
            }

        } catch (IOException e) {

            System.out.println(
                    "Client disconnected: " + clientId
            );

        } finally {

            // Mettre l'utilisateur hors ligne
            if (authenticatedUser != null) {
                userDAO.updateUserStatus(
                        authenticatedUser.getId(), false
                );
            }

            clientManager.removeClient(this);

            try {
                socket.close();
            } catch (IOException e) {
                System.err.println(e.getMessage());
            }

            System.out.println(
                    "Connection closed: " + clientId
            );
        }
    }

    // Traiter la demande d'authentification
    private void handleLogin(String[] parts) {

        if (parts.length != 3) {
            sendMessage("LOGIN_FAILED");
            return;
        }

        if (authenticatedUser != null) {
            sendMessage("ALREADY_AUTHENTICATED");
            return;
        }

        String phone = parts[1];

        try {

            String password = new String(
                    Base64.getDecoder().decode(parts[2]),
                    StandardCharsets.UTF_8
            );

            User user = userDAO.authenticate(phone, password);

            if (user != null) {

                authenticatedUser = user;

                userDAO.updateUserStatus(
                        user.getId(), true
                );

                sendMessage("LOGIN_SUCCESS");

                System.out.println(
                        "Authenticated user: " + user.getUsername()
                );

            } else {

                sendMessage("LOGIN_FAILED");
            }

        } catch (IllegalArgumentException e) {

            sendMessage("LOGIN_FAILED");
        }
    }

    public void sendMessage(String message) {

        synchronized (writeLock) {

            if (output != null) {
                output.println(message);
            }
        }
    }
}
