package com.whatsapp.integration;

import com.whatsapp.client.ChatClient;
import com.whatsapp.dao.UserDAO;
import com.whatsapp.database.DatabaseConnection;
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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Opt-in tests for the socket authentication commands (LOGIN, REGISTER, LOGOUT),
 * always against a disposable MySQL schema, never the application's database.
 * Set WHATSAPP_TEST_DB_PASSWORD to run; host, port and user have optional overrides.
 */
@EnabledIfEnvironmentVariable(named = "WHATSAPP_TEST_DB_PASSWORD", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class AuthIntegrationTest {
    private static final String PASSWORD = "secret-de-test";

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
                for (String command : sql.split(";")) {
                    if (!command.isBlank()) {
                        statement.execute(command);
                    }
                }
            }
        }
    }

    @BeforeEach
    void startServer() throws Exception {
        serverFailure = null;
        DatabaseConnection database = new DatabaseConnection(this::connection);
        server = new Server(0, new ChatRepository(this::connection), new UserDAO(database));
        serverThread = new Thread(() -> {
            try {
                server.start();
            } catch (Throwable error) {
                serverFailure = error;
            }
        }, "integration-auth-server");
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
    void loginAcceptsPhoneOrUsernameAndTracksPresence() throws Exception {
        userDAO().addUser(new User("alice_test", "Alice Test", "+212600000001", PASSWORD));

        ChatClient client = client();
        User byPhone = await(client.login("+212600000001", PASSWORD));
        assertEquals("alice_test", byPhone.getUsername());
        assertTrue(byPhone.getId() > 0);
        assertNull(byPhone.getPassword(), "The password hash must never leave the server");
        assertTrue(isOnline(byPhone.getId()), "A logged-in user must be marked online");

        assertThrows(ExecutionException.class, () -> await(client.login("+212600000001", PASSWORD)),
                "A second login on the same connection must be rejected");
        assertThrows(ExecutionException.class, () -> await(client.login("+212600000001", "mauvais-mot-de-passe")),
                "A wrong password must be rejected");

        ChatClient other = client();
        User byUsername = await(other.login("alice_test", PASSWORD));
        assertEquals(byPhone.getId(), byUsername.getId(), "Login must accept the username as well as the phone");
    }

    @Test
    void registerCreatesAccountThenLoginWorksOnANewConnection() throws Exception {
        ChatClient client = client();
        User registered = await(client.register("Bob Test", "bob_test", "+212600000002", PASSWORD));
        assertEquals("bob_test", registered.getUsername());
        assertTrue(registered.getId() > 0);
        assertNull(registered.getPassword(), "The password hash must never leave the server");
        assertTrue(isOnline(registered.getId()));

        assertEquals(1, countUsersWithPhone("+212600000002"), "Exactly one account must exist for the phone");
        assertNotEquals(PASSWORD, storedPasswordHash(registered.getId()),
                "The stored password must be hashed, not plaintext");

        assertThrows(ExecutionException.class,
                () -> await(client.register("Copy Test", "copy_test", "+212600000002", PASSWORD)),
                "A duplicate phone number must be rejected");
        assertThrows(ExecutionException.class,
                () -> await(client.register("Copy Test", "bob_test", "+212699999999", PASSWORD)),
                "A duplicate username must be rejected");

        ChatClient newcomer = client();
        User loggedIn = await(newcomer.login("+212600000002", PASSWORD));
        assertEquals(registered.getId(), loggedIn.getId());
    }

    @Test
    void logoutClearsSessionAndAllowsSigningBackIn() throws Exception {
        userDAO().addUser(new User("carol_test", "Carol Test", "+212600000003", PASSWORD));

        ChatClient client = client();
        User user = await(client.login("+212600000003", PASSWORD));
        assertTrue(isOnline(user.getId()));
        await(client.logout());
        assertFalse(isOnline(user.getId()), "A logged-out user must be marked offline");
        assertThrows(ExecutionException.class, () -> await(client.listContacts()),
                "Chat commands must require an authenticated session after logout");

        User again = await(client.login("carol_test", PASSWORD));
        assertEquals(user.getId(), again.getId(), "The same connection must accept a new login after logout");
    }

    private Connection connection() throws SQLException {
        return DriverManager.getConnection(schemaUrl, databaseUser, databasePassword);
    }

    private UserDAO userDAO() {
        return new UserDAO(new DatabaseConnection(this::connection));
    }

    private ChatClient client() throws Exception {
        ChatClient client = new ChatClient("127.0.0.1", server.getPort());
        clients.add(client);
        await(client.connect());
        return client;
    }

    private boolean isOnline(long userId) throws SQLException {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("SELECT is_online FROM users WHERE id = ?")) {
            statement.setLong(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next(), "The user must exist");
                return result.getBoolean(1);
            }
        }
    }

    private int countUsersWithPhone(String phone) throws SQLException {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM users WHERE phone_number = ?")) {
            statement.setString(1, phone);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getInt(1);
            }
        }
    }

    private String storedPasswordHash(long userId) throws SQLException {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("SELECT password FROM users WHERE id = ?")) {
            statement.setLong(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(8, TimeUnit.SECONDS);
    }

    private static String environment(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
