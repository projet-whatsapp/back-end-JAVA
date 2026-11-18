
package com.whatsapp.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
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
                    new InputStreamReader(socket.getInputStream())
            );

            output = new PrintWriter(
                    socket.getOutputStream(), true
            );

            sendMessage("CONNECTED|" + clientId);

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

    public void sendMessage(String message) {

        synchronized (writeLock) {

            if (output != null) {
                output.println(message);
            }
        }
    }
}
