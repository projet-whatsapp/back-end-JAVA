package com.whatsapp.ui.auth;

import com.whatsapp.model.User;

import java.util.concurrent.CompletableFuture;

/** Placeholder until the server exposes LOGIN and REGISTER commands. */
public final class StubAuthService implements AuthService {

    private static final String MESSAGE =
            "Sign-in and registration aren't connected to the server yet. "
                    + "Use \"Continue as existing user\" below to test chat.";

    @Override
    public CompletableFuture<User> login(String identifier, String password) {
        return CompletableFuture.failedFuture(new UnavailableException(MESSAGE));
    }

    @Override
    public CompletableFuture<User> register(String fullName, String username, String phoneNumber, String password) {
        return CompletableFuture.failedFuture(new UnavailableException(
                "Registration isn't connected to the server yet. "
                        + "An account created by your team's registration feature can sign in here once available."));
    }
}
