
package com.whatsapp.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;

public class ClientSocket {

    private static final String HOST = "localhost";
    private static final int PORT = 5000;

    private Socket socket;
    private BufferedReader input;
    private PrintWriter output;

    // Connexion au serveur
    public boolean connect() {

        try {
            socket = new Socket(HOST, PORT);

            input = new BufferedReader(
                    new InputStreamReader(socket.getInputStream())
            );

            output = new PrintWriter(
                    socket.getOutputStream(), true
            );

            System.out.println("Connected to WhatsApp Server!");

            return true;

        } catch (IOException e) {
            System.err.println("Connection failed: " + e.getMessage());
            return false;
        }
    }

    // Envoyer un message au serveur
    public void sendMessage(String message) {

        if (output != null) {
            output.println(message);
        }
    }

    // Recevoir un message du serveur
    public String receiveMessage() {

        try {
            if (input != null) {
                return input.readLine();
            }
        } catch (IOException e) {
            System.err.println("Receive error: " + e.getMessage());
        }

        return null;
    }

    // Fermer la connexion
    public void disconnect() {

        try {
            if (socket != null && !socket.isClosed()) {
                sendMessage("QUIT");
                socket.close();
            }

            System.out.println("Disconnected from server!");

        } catch (IOException e) {
            System.err.println("Disconnection error: " + e.getMessage());
        }
    }

    // Vérifier si le client est connecté
    public boolean isConnected() {
        return socket != null
                && socket.isConnected()
                && !socket.isClosed();
    }
}
