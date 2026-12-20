
package com.whatsapp.ui.auth;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.User;
import com.whatsapp.ui.ChatSession;

import java.util.concurrent.CompletableFuture;

public final class SocketAuthService implements AuthService {

    private final ChatClient client;

    public SocketAuthService() {
        this.client = ChatSession.getInstance().getClient();
    }

    @Override
    public CompletableFuture<User> login(
            String identifier,
            String password
    ) {
        return client.connect()
                .thenCompose(ignored ->
                        client.login(identifier, password)
                );
    }

    @Override
    public CompletableFuture<User> register(
            String fullName,
            String username,
            String phoneNumber,
            String password
    ) {
        return client.connect()
                .thenCompose(ignored ->
                        client.register(
                                fullName,
                                username,
                                phoneNumber,
                                password
                        )
                );
    }
}
