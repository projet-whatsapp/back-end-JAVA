
package com.whatsapp.ui.auth;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Server-backed authentication over the shared chat socket, so the chat
 *  connection itself is the authenticated session. */
public final class SocketAuthService implements AuthService {

    private final ChatSession session;

    public SocketAuthService() {
        this(ChatSession.getInstance());
    }

    public SocketAuthService(ChatSession session) {
        this.session = Objects.requireNonNull(session);
    }

    @Override
    public CompletableFuture<User> login(String identifier, String password) {
        ChatClient client = session.getClient();
        return client.connect().thenCompose(ignored -> client.login(identifier, password));
    }

    @Override
    public CompletableFuture<User> register(String fullName, String username, String phoneNumber, String password) {
        ChatClient client = session.getClient();
        return client.connect().thenCompose(ignored -> client.register(fullName, username, phoneNumber, password));
    }
}
