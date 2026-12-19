package com.whatsapp.ui;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.User;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;

/** UI session; the existing-user selector can later be replaced by the authentication feature. */
public final class ChatSession implements AutoCloseable {
    private static final ChatSession INSTANCE = new ChatSession();
    private final ChatClient client = new ChatClient();
    private final ObjectProperty<User> currentUser = new SimpleObjectProperty<>();

    private ChatSession() { }

    public static ChatSession getInstance() { return INSTANCE; }
    public ChatClient getClient() { return client; }
    public ObjectProperty<User> currentUserProperty() { return currentUser; }
    public User getCurrentUser() { return currentUser.get(); }
    public void setCurrentUser(User user) { currentUser.set(user); }

    @Override
    public void close() { client.close(); }
}
