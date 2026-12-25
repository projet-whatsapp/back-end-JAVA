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
        assertFalse(isOnline(registered.getId()), "Registration returns to sign-in without authenticating");
        assertThrows(ExecutionException.class, () -> await(client.listContacts()));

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
        assertTrue(isOnline(loggedIn.getId()));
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

    @Test
    void groupMembershipCallsAndScopedDeletionSurviveReconnect(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws Exception {
        ChatClient a = client(), b = client(), c = client();
        await(a.register("Group Admin", "admin_test", "+212600000021", PASSWORD));
        await(b.register("Member Two", "second_test", "+212600000022", PASSWORD));
        await(c.register("Member Three", "third_test", "+212600000023", PASSWORD));
        long admin = await(a.login("admin_test", PASSWORD)).getId();
        long bob = await(b.login("second_test", PASSWORD)).getId();
        long third = await(c.login("third_test", PASSWORD)).getId();
        await(a.addContact("second_test"));
        await(a.addContact("third_test"));
        long direct = await(a.openDirectConversation(bob)).getId();
        var pair = java.util.Set.of(admin, bob);
        var all = java.util.Set.of(admin, bob, third);
        long group = await(a.saveGroup(new com.whatsapp.model.GroupEdit(0, "Planning", "Schedule", null, pair, java.util.Set.of())));
        assertNotEquals(direct, group);
        assertEquals(direct, await(a.openDirectConversation(bob)).getId());
        assertThrows(ExecutionException.class, () -> await(c.listMessages(group)));
        var update = new com.whatsapp.model.GroupEdit(group, "Studio", "Schedule", null, all, pair);
        assertThrows(ExecutionException.class, () -> await(b.saveGroup(update)));
        assertThrows(ExecutionException.class, () -> await(a.startCall(third, "AUDIO", group)));
        await(a.saveGroup(update));
        var chat = await(c.listConversations()).getFirst();
        assertTrue(chat.isGroup());
        assertEquals(3, chat.getParticipants().size());
        assertEquals("Studio", chat.getTitle());
        assertEquals(admin, chat.getAdminId());
        var bobEvents = new java.util.concurrent.LinkedBlockingQueue<Long>();
        var adminEvents = new java.util.concurrent.LinkedBlockingQueue<Long>();
        var thirdEvents = new java.util.concurrent.LinkedBlockingQueue<Long>();
        a.addEventListener(e -> { if ("MESSAGE_DELETED".equals(e.type())) adminEvents.add(e.payload().getAsJsonObject().get("messageId").getAsLong()); });
        b.addEventListener(e -> { if ("MESSAGE_DELETED".equals(e.type())) bobEvents.add(e.payload().getAsJsonObject().get("messageId").getAsLong()); });
        c.addEventListener(e -> { if ("MESSAGE_DELETED".equals(e.type())) thirdEvents.add(e.payload().getAsJsonObject().get("messageId").getAsLong()); });
        var invite = new CompletableFuture<Long>();
        b.addEventListener(e -> { if ("INCOMING_CALL".equals(e.type())) invite.complete(e.payload().getAsJsonObject().get("groupId").getAsLong()); });
        var call = await(a.startGroupCall(group, "VIDEO"));
        assertEquals(group, await(invite));
        String callId = call.get("callId").getAsString();
        await(b.acceptCall(callId));
        long shared = await(a.sendMessage(group, "During call")).getId();
        assertEquals("During call", await(c.listMessages(group)).getFirst().getContent());
        await(a.endCall(callId));
        long privateId = await(a.sendMessage(direct, "Private")).getId();
        assertThrows(ExecutionException.class, () -> await(b.deleteMessage(direct, privateId, true)));
        assertThrows(ExecutionException.class, () -> await(c.deleteMessage(direct, privateId, false)));
        assertThrows(ExecutionException.class, () -> await(a.deleteMessage(group, privateId, true)));
        var development = client();
        await(development.selectUser(admin));
        assertThrows(ExecutionException.class, () -> await(development.deleteMessage(privateId)));
        development.close();
        await(b.deleteMessage(direct, privateId, false));
        assertEquals(privateId, bobEvents.poll(3, TimeUnit.SECONDS));
        assertTrue(adminEvents.isEmpty());
        assertTrue(await(b.listMessages(direct)).isEmpty());
        assertEquals("Private", await(a.listMessages(direct)).getFirst().getContent());
        long second = await(a.sendMessage(direct, "Remove this")).getId();
        await(a.deleteMessage(second));
        assertEquals(second, bobEvents.poll(3, TimeUnit.SECONDS));
        assertEquals(second, adminEvents.poll(3, TimeUnit.SECONDS));
        assertTrue(thirdEvents.isEmpty());
        await(a.deleteMessage(group, shared, true));
        for (var events : java.util.List.of(adminEvents, bobEvents, thirdEvents))
            assertEquals(shared, events.poll(3, TimeUnit.SECONDS));
        b.close();
        var fresh = client();
        await(fresh.login("second_test", PASSWORD));
        for (long id : new long[]{direct, group}) {
            var messages = await(fresh.listMessages(id));
            assertEquals(1, messages.size());
            assertTrue(messages.getFirst().isDeleted());
            assertNull(messages.getFirst().getContent());
        }
        assertTrue(await(fresh.listConversations()).stream().allMatch(con -> con.getLatest().isDeleted()));
        // Exercise the actual download client and media server on an isolated port.
        String stored = java.util.UUID.randomUUID() + ".png";
        var image = tmp.resolve(stored);
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(60, 40, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "png", image.toFile());
        var photo = new ChatRepository(this::connection).saveAttachment(admin, group, "Caption", "sample.png",
                image.toString(), com.whatsapp.model.FileType.IMAGE, "image/png", java.nio.file.Files.size(image));
        try (var media = new com.whatsapp.server.MediaTransferServer(0, tmp)) {
            media.start();
            try (var downloader = new ChatClient("127.0.0.1", server.getPort(), media.getPort())) {
                await(downloader.connect());
                await(downloader.login("third_test", PASSWORD));
                var sent = await(downloader.listMessages(group)).getLast();
                assertEquals("Caption", sent.getContent());
                var saved = tmp.resolve("saved.png");
                await(downloader.downloadAttachment(sent.getAttachment().getStoredName(), saved.toFile()));
                assertEquals(-1L, java.nio.file.Files.mismatch(image, saved));
            }
        }
        await(a.deleteMessage(group, photo.getId(), true));
        assertNull(await(fresh.listMessages(group)).getLast().getAttachment());
        var wav = tmp.resolve("recording.wav");
        var format = new javax.sound.sampled.AudioFormat(16000, 16, 1, true, false);
        try (var audio = new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(new byte[32000]), format, 16000)) {
            javax.sound.sampled.AudioSystem.write(audio, javax.sound.sampled.AudioFileFormat.Type.WAVE, wav.toFile());
        }
        var voice = await(a.sendVoiceMessage(group, wav));
        assertArrayEquals(java.nio.file.Files.readAllBytes(wav), java.nio.file.Files.readAllBytes(await(c.downloadVoice(voice.getAttachmentId()))));
        await(a.deleteMessage(group, voice.getId(), true));
        var redacted = await(fresh.listMessages(group)).getLast();
        assertTrue(redacted.isDeleted());
        assertNull(redacted.getAttachment());
        assertThrows(ExecutionException.class, () -> await(fresh.downloadVoice(voice.getAttachmentId())));
        await(a.saveGroup(new com.whatsapp.model.GroupEdit(group, "Studio", "", null, pair, all)));
        assertThrows(ExecutionException.class, () -> await(c.listMessages(group)));
        await(a.leaveGroup(group));
        assertThrows(ExecutionException.class, () -> await(a.listMessages(group)));
        assertEquals(bob, await(fresh.listConversations()).stream().filter(con -> con.getId()==group).findFirst().orElseThrow().getAdminId());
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
