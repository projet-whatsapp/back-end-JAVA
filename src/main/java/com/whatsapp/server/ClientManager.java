
package com.whatsapp.server;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class ClientManager {

    private final ConcurrentHashMap<UUID, ClientHandler> clients =
            new ConcurrentHashMap<>();

    public void addClient(ClientHandler client) {

        clients.put(client.getClientId(), client);

        System.out.println(
                "Client added. Total clients: " + clients.size()
        );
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
}
