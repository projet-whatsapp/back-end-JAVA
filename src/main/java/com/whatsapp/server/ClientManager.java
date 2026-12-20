
package com.whatsapp.server;

import com.whatsapp.model.Message;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.protocol.Protocol.Envelope;
import com.whatsapp.repository.ChatRepository;

import java.sql.SQLException;
import java.util.Set;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public class ClientManager {

    private final ConcurrentHashMap<UUID, ClientHandler> clients = new ConcurrentHashMap<>();

    public void addClient(ClientHandler client) {
        clients.put(client.getClientId(), client);
    }

    /** Keep presence correct when several windows use the same development user. */
    public synchronized void selectUser(ClientHandler client, long userId, ChatRepository repository)
            throws SQLException {

        if (client.getUserId() != null && client.getUserId() != userId) {
            throw new IllegalArgumentException("Reconnect before selecting another user.");
        }

        repository.setOnline(userId, true);
        client.setUserId(userId);
    }
    public boolean isOnline(long userId) {
        return clients.values().stream()
                .anyMatch(c -> c.getUserId() != null && c.getUserId() == userId);
    }

    public boolean isViewing(long userId, long conversationId) {
        return clients.values().stream()
                .anyMatch(c -> c.getUserId() != null && c.getUserId() == userId
                        && c.getViewingConversationId() == conversationId);
    }

    /** Detach an authenticated user without closing the TCP connection (LOGOUT). */
    public synchronized void clearUser(ClientHandler client, ChatRepository repository) {
        Long userId = client.getUserId();
        if (userId == null) return;

        if (clients.values().stream().noneMatch(other -> other != client
                && userId.equals(other.getUserId()))) {
            try {
                repository.setOnline(userId, false);
            } catch (SQLException exception) {
                System.err.println("Could not update user's presence during logout.");
            }
        }
        client.setUserId(null);
    }

    public synchronized void removeClient(ClientHandler client, ChatRepository repository) {

        Long userId = client.getUserId();

        if (userId != null && clients.values().stream()
                .noneMatch(other -> other != client && userId.equals(other.getUserId()))) {

            try {
                repository.setOnline(userId, false);
            } catch (SQLException exception) {
                System.err.println("Could not update disconnected user's presence.");
            }
        }

        clients.remove(client.getClientId());
    }

    public void publishMessage(Message message, Set<Long> members) {

        String frame = Protocol.JSON.toJson(
                Protocol.Envelope.event("MESSAGE_RECEIVED", message)
        );

        for (ClientHandler client : clients.values()) {
            if (client.getUserId() != null && members.contains(client.getUserId())) {
                client.sendMessage(frame);
            }
        }
    }

    public void publishEvent(
            String type,
            Object payload,
            Set<Long> members
    ) {
        String frame = Protocol.JSON.toJson(
                Protocol.Envelope.event(type, payload)
        );

        for (ClientHandler client : clients.values()) {
            if (client.getUserId() != null
                    && members.contains(client.getUserId())) {
                client.sendMessage(frame);
            }
        }
    }

    /**
     * Sends an event to all connected clients belonging to a specific user.
     */
    public boolean sendToUser(long userId, Envelope event) {
        String frame = Protocol.JSON.toJson(event);
        boolean delivered = false;

        for (ClientHandler client : clients.values()) {
            if (client.getUserId() != null
                    && client.getUserId() == userId) {
                client.sendMessage(frame);
                delivered = true;
            }
        }

        return delivered;
    }

    public boolean hasOtherSession(ClientHandler currentClient, long userId) {
        return clients.values().stream()
                .anyMatch(client -> client != currentClient
                        && client.getUserId() != null
                        && client.getUserId() == userId);
    }

    public int getClientCount() {
        return clients.size();
    }

    public void closeAll() {

        List<ClientHandler> snapshot = List.copyOf(clients.values());

        snapshot.forEach(ClientHandler::close);

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);

        for (ClientHandler client : snapshot) {
            try {
                client.awaitFinished(deadline - System.nanoTime());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}

