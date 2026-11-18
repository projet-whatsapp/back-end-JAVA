
package com.whatsapp.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

public class Server {

    private static final int PORT = 5000;

    private ServerSocket serverSocket;

    private final ClientManager clientManager =
            new ClientManager();

    public void start() {

        try {
            serverSocket = new ServerSocket(PORT);

            System.out.println("================================");
            System.out.println("WhatsApp Server started!");
            System.out.println("Port: " + PORT);
            System.out.println("Waiting for clients...");
            System.out.println("================================");

            while (!serverSocket.isClosed()) {

                // Attendre une nouvelle connexion
                Socket clientSocket = serverSocket.accept();

                System.out.println(
                        "New client connected: "
                                + clientSocket.getRemoteSocketAddress()
                );

                // Créer un gestionnaire pour ce client
                ClientHandler clientHandler =
                        new ClientHandler(clientSocket, clientManager);

                // Enregistrer le client
                clientManager.addClient(clientHandler);

                // Créer un nouveau thread
                Thread clientThread = new Thread(clientHandler);

                clientThread.start();
            }

        } catch (IOException e) {

            if (serverSocket == null || !serverSocket.isClosed()) {
                System.err.println("Server error: " + e.getMessage());
            }

        } finally {
            stop();
        }
    }

    public void stop() {

        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }

            System.out.println("Server stopped.");

        } catch (IOException e) {
            System.err.println(e.getMessage());
        }
    }
}
