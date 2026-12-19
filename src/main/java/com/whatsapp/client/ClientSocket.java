
package com.whatsapp.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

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

            // Lire le message de bienvenue du serveur
            String response = input.readLine();

            if (response == null || !response.startsWith("CONNECTED|")) {
                disconnect();
                return false;
            }

            System.out.println("Connected to WhatsApp Server!");

            return true;

        } catch (IOException e) {

            System.err.println(
                    "Connection failed: " + e.getMessage()
            );

            return false;
        }
    }

    // Authentifier un utilisateur
    public boolean login(String phone, String password) {

        if (!isConnected()) {
            System.out.println("Client is not connected!");
            return false;
        }

        if (phone == null || password == null
                || phone.isEmpty() || password.isEmpty()) {

            System.out.println("Veuillez remplir tous les champs !");
            return false;
        }

        // Encoder le mot de passe pour protéger le format du protocole
        String encodedPassword = Base64.getEncoder().encodeToString(
                password.getBytes(StandardCharsets.UTF_8)
        );

        // Envoyer la commande LOGIN
        sendMessage("LOGIN|" + phone + "|" + encodedPassword);

        // Recevoir la réponse du serveur
        String response = receiveMessage();

        if ("LOGIN_SUCCESS".equals(response)) {

            System.out.println("Connexion réussie !");
            return true;

        } else if ("LOGIN_FAILED".equals(response)) {

            System.out.println("Numéro ou mot de passe incorrect !");
            return false;

        } else if ("ALREADY_AUTHENTICATED".equals(response)) {

            System.out.println("Utilisateur déjà authentifié !");
            return false;
        }

        System.out.println("Erreur d'authentification : " + response);

        return false;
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

            System.err.println(
                    "Receive error: " + e.getMessage()
            );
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

            System.err.println(
                    "Disconnection error: " + e.getMessage()
            );
        }
    }

    // Vérifier si le client est connecté
    public boolean isConnected() {

        return socket != null
                && socket.isConnected()
                && !socket.isClosed();
    }
}
