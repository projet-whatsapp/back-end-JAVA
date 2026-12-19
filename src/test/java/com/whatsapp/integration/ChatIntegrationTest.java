package com.whatsapp.integration;

import com.whatsapp.client.ChatClient;
import com.whatsapp.model.Conversation;
import com.whatsapp.model.Message;
import com.whatsapp.model.User;
import com.whatsapp.repository.ChatRepository;
import com.whatsapp.server.Server;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in tests against a disposable MySQL schema, never the application's database.
 * Set WHATSAPP_TEST_DB_PASSWORD to run; host, port and user have optional overrides.
 */
@EnabledIfEnvironmentVariable(named = "WHATSAPP_TEST_DB_PASSWORD", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class ChatIntegrationTest {
    private static final long ALICE = 1;
    private static final long BOB = 2;
    private static final long OUTSIDER = 3;

    private final String schema = "codex_whatsapp_test_" + UUID.randomUUID().toString().replace("-", "");
    private final List<ChatClient> clients = new ArrayList<>();
    private String rootUrl;
    private String schemaUrl;
    private String databaseUser;
    private String databasePassword;
    private boolean schemaCreated;
    private Server server;
    private Thread serverThread;
    private volatile Throwable serverFailure;

    @BeforeAll
    void createDisposableSchema() throws Exception {
        String host = environment("WHATSAPP_TEST_DB_HOST", "127.0.0.1");
        String port = environment("WHATSAPP_TEST_DB_PORT", "3306");
        databaseUser = environment("WHATSAPP_TEST_DB_USER", "root");
        databasePassword = System.getenv("WHATSAPP_TEST_DB_PASSWORD");
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=UTF-8&connectionTimeZone=UTC";
        rootUrl = "jdbc:mysql://" + host + ":" + port + "/" + options;
        schemaUrl = "jdbc:mysql://" + host + ":" + port + "/" + schema + options;
        try (Connection connection = DriverManager.getConnection(rootUrl, databaseUser, databasePassword);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
            schemaCreated = true;
        }
        try (InputStream input = getClass().getResourceAsStream("/db/app_whatsapp-schema.sql")) {
            assertNotNull(input, "The exported MySQL schema must be on the test classpath");
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("(?m)^\\s*--.*$", "");
            try (Connection connection = connection(); Statement statement = connection.createStatement()) {
                // This fixture contains only simple table/index/foreign-key DDL, no stored routines.
                for (String command : sql.split(";")) {
                    if (!command.isBlank()) {
                        statement.execute(command);
                    }
                }
                statement.executeUpdate("""
                        INSERT INTO users (id, username, full_name, phone_number, password)
                        VALUES (1, 'alice_test', 'Alice Test', '+212600000001', 'test-fixture-only'),
                               (2, 'bob_test', 'Bob Test', '+212600000002', 'test-fixture-only'),
                               (3, 'outsider_test', 'Outside User', '+212600000003', 'test-fixture-only')
                        """);
            }
        }
    }

    @BeforeEach
    void startServer() throws Exception {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM conversations");
            statement.executeUpdate("DELETE FROM contacts");
            statement.executeUpdate("UPDATE users SET is_online = 0");
        }
        serverFailure = null;
        server = new Server(0, new ChatRepository(this::connection));
        serverThread = new Thread(() -> {
            try {
                server.start();
            } catch (Throwable error) {
                serverFailure = error;
            }
        }, "integration-chat-server");
        serverThread.setDaemon(true);
        serverThread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (server.getPort() == 0 && serverFailure == null && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        assertNull(serverFailure, "The test socket server must start");
        assertTrue(server.getPort() > 0, "The test socket server must bind within five seconds");
    }

    @AfterEach
    void stopServer() throws Exception {
        for (ChatClient client : clients) {
            client.close();
        }
        clients.clear();
        if (server != null) {
            server.stop();
        }
        if (serverThread != null) {
            serverThread.join(5_000);
            assertFalse(serverThread.isAlive(), "Stopping the server must unblock accept()");
        }
    }

    @AfterAll
    void removeDisposableSchema() throws Exception {
        // Guard both the generated identifier and ownership before issuing DROP DATABASE.
        if (schemaCreated && schema.matches("codex_whatsapp_test_[a-f0-9]{32}")) {
            try (Connection connection = DriverManager.getConnection(rootUrl, databaseUser, databasePassword);
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("DROP DATABASE `" + schema + "`");
            }
        }
    }

    @Test
    void existingUserSelectionIsRequiredAndContactsArePersistent() throws Exception {
        ChatClient alice = client();
        List<User> users = await(alice.listUsers());
        assertEquals(3, users.size());
        assertTrue(users.stream().anyMatch(user -> user.getId() == ALICE && user.getUsername().equals("alice_test")));
        assertThrows(ExecutionException.class, () -> await(alice.listContacts()));
        assertThrows(ExecutionException.class, () -> await(alice.selectUser(999_999)));

        assertEquals(ALICE, await(alice.selectUser(ALICE)).getId());
        User contact = await(alice.addContact("bob_test"));
        assertEquals(BOB, contact.getId());
        assertEquals(BOB, await(alice.addContact("+212600000002")).getId());
        assertEquals(1, await(alice.listContacts()).size(), "Adding the same contact twice must be idempotent");
        assertThrows(ExecutionException.class, () -> await(alice.addContact("missing_user")));
        assertThrows(ExecutionException.class, () -> await(alice.addContact("alice_test")));

        alice.close();
        ChatClient reconnected = selectedClient(ALICE);
        assertEquals(List.of(BOB), await(reconnected.listContacts()).stream().map(User::getId).toList());
    }

    @Test
    void privateMessagesArePersistedDeliveredAndRestrictedToMembers() throws Exception {
        ChatClient alice = selectedClient(ALICE);
        ChatClient bob = selectedClient(BOB);
        ChatClient outsider = selectedClient(OUTSIDER);
        BlockingQueue<Message> bobEvents = new LinkedBlockingQueue<>();
        BlockingQueue<Message> outsiderEvents = new LinkedBlockingQueue<>();
        bob.addMessageListener(bobEvents::add);
        outsider.addMessageListener(outsiderEvents::add);

        await(alice.addContact("bob_test"));
        Conversation conversation = await(alice.openDirectConversation(BOB));
        await(bob.addContact("alice_test"));
        assertEquals(conversation.getId(), await(bob.openDirectConversation(ALICE)).getId());
        assertEquals(1, await(alice.listConversations()).size());
        assertEquals(1, await(bob.listConversations()).size());
        assertTrue(await(outsider.listConversations()).isEmpty());

        String content = "Bonjour 👋\nمرحبا | message avec accents : été";
        Message sent = await(alice.sendMessage(conversation.getId(), content));
        assertTrue(sent.getId() > 0, "Only a persisted message should be acknowledged");
        assertEquals(ALICE, sent.getSenderId());
        assertEquals(content, sent.getContent());
        Message received = bobEvents.poll(5, TimeUnit.SECONDS);
        assertNotNull(received, "The other conversation member must receive a live message event");
        assertEquals(sent.getId(), received.getId());
        assertEquals(content, received.getContent());

        assertThrows(ExecutionException.class, () -> await(outsider.listMessages(conversation.getId())));
        assertThrows(ExecutionException.class, () -> await(outsider.sendMessage(conversation.getId(), "forbidden")));
        // The completed request acts as a read barrier on the outsider's socket.
        assertTrue(await(outsider.listConversations()).isEmpty());
        assertTrue(outsiderEvents.isEmpty(), "Private events must not be broadcast to nonmembers");
        assertThrows(ExecutionException.class, () -> await(alice.sendMessage(conversation.getId(), "   ")));

        bob.close();
        ChatClient reconnectedBob = selectedClient(BOB);
        List<Message> history = await(reconnectedBob.listMessages(conversation.getId()));
        assertEquals(1, history.size(), "Rejected sends must not create rows");
        assertEquals(sent.getId(), history.getFirst().getId());
        assertEquals(content, history.getFirst().getContent());
    }

    @Test
    void simultaneousOpenFromBothMembersCreatesOneDirectConversation() throws Exception {
        ChatClient alice = selectedClient(ALICE);
        ChatClient bob = selectedClient(BOB);
        await(alice.addContact("bob_test"));
        await(bob.addContact("alice_test"));
        CompletableFuture<Conversation> fromAlice = alice.openDirectConversation(BOB);
        CompletableFuture<Conversation> fromBob = bob.openDirectConversation(ALICE);
        assertEquals(await(fromAlice).getId(), await(fromBob).getId());
        assertEquals(1, await(alice.listConversations()).size());
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             var result = statement.executeQuery("SELECT COUNT(*) FROM conversations")) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
        }
    }

    @Test
    void stoppingServerDisconnectsConnectedClients() throws Exception {
        ChatClient client = selectedClient(ALICE);
        CountDownLatch disconnected = new CountDownLatch(1);
        client.addDisconnectListener(reason -> disconnected.countDown());
        server.stop();
        assertTrue(disconnected.await(5, TimeUnit.SECONDS));
        assertFalse(client.isConnected());
        assertThrows(ExecutionException.class, () -> await(client.listConversations()));
    }

    private Connection connection() throws SQLException {
        return DriverManager.getConnection(schemaUrl, databaseUser, databasePassword);
    }

    private ChatClient client() throws Exception {
        ChatClient client = new ChatClient("127.0.0.1", server.getPort());
        clients.add(client);
        await(client.connect());
        return client;
    }

    private ChatClient selectedClient(long id) throws Exception {
        ChatClient client = client();
        await(client.selectUser(id));
        return client;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(8, TimeUnit.SECONDS);
    }

    private static String environment(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
