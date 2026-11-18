
package com.whatsapp.server;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class ClientManager {

    private final ConcurrentHashMap<UUID, ClientHandler> clients =
            new ConcurrentHashMap<>();

    private boolean closed;

    public synchronized boolean addClient(ClientHandler client) {

        if (closed) {
            client.close();
            return false;
        }

        clients.put(client.getClientId(), client);

        System.out.println(
                "Client added. Total clients: " + clients.size()
        );
        return true;
    }

    public void removeClient(ClientHandler client) {

        clients.remove(client.getClientId());

        System.out.println(
                "Client removed. Total clients: " + clients.size()
        );
    }

    public void broadcast(String message) {

        for (ClientHandler client : clients.values()) {
            client.sendMessage(message);
        }
    }

    public int getClientCount() {
        return clients.size();
    }

    public synchronized void closeAll() {
        closed = true;
        for (ClientHandler client : clients.values()) {
            client.close();
        }
        clients.clear();
    }
}
