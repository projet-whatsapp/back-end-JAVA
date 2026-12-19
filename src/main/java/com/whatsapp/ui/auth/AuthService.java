package com.whatsapp.ui.auth;

import com.whatsapp.model.User;

import java.util.concurrent.CompletableFuture;

/** Frontend boundary for authentication; the socket auth module will provide the server-backed implementation. */
public interface AuthService {

    CompletableFuture<User> login(String identifier, String password);

    CompletableFuture<User> register(String fullName, String username, String phoneNumber, String password);

    final class UnavailableException extends RuntimeException {
        public UnavailableException(String message) {
            super(message);
        }
    }
}
