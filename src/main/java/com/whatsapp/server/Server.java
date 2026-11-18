
package com.whatsapp.server;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

public class Server {

    private final int port;

    private volatile ServerSocket serverSocket;

    private boolean stopped;

    private final ClientManager clientManager =
            new ClientManager();

    public Server() {
        this(5000);
    }

    public Server(int port) {
        this.port = port;
    }

    public int getPort() {
        ServerSocket listener = serverSocket;
        return listener == null ? port : listener.getLocalPort();
    }

    public void start() {

        try {
            synchronized (this) {
                if (stopped) {
                    return;
                }
                serverSocket = new ServerSocket(port);
            }

            System.out.println("================================");
            System.out.println("WhatsApp Server started!");
            System.out.println("Port: " + getPort());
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

                // Créer un nouveau thread
                Thread clientThread = new Thread(clientHandler, "server-client-" + clientHandler.getClientId());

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

    public synchronized void stop() {

        if (stopped) {
            return;
        }
        stopped = true;

        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }

            System.out.println("Server stopped.");

        } catch (IOException e) {
            System.err.println(e.getMessage());
        } finally {
            clientManager.closeAll();
        }
    }
}
