# WhatsApp desktop chat

Java 21 / JavaFX client with a MySQL-backed TCP chat server. Lombok generates the
accessors for the seven database models. The JavaFX client sends JSON commands
over a socket; only the server opens JDBC connections.

## Run locally

1. Import `app_whatsapp-1.sql` into the `app_whatsapp` MySQL database.
2. Start MySQL and check the connection settings below.
3. Start the server in one terminal:

   ```powershell
   mvn javafx:run "-Djavafx.mainClass=com.whatsapp.ServerLauncher"
   ```

4. Start the desktop client in another terminal:

   ```powershell
   mvn javafx:run
   ```

5. Expand **Developer tools** above the conversation list, choose an existing
   database user, and click **Use this user** (this panel opens automatically
   when no authenticated session is active). Add a contact by their username or
   phone number, select that contact, and click **Open chat**.
   Open a second client window with another existing user to test live messages.
   Messages are saved before they are delivered; recent history remains after
   reconnecting. Ctrl+Enter sends a message.

Login and registration belong to a separate feature. The existing-user selector
is a temporary development entry point, not authentication. The server listens
on loopback by default. Replace `SELECT_USER` with the team's authenticated
session before using the application outside a trusted local development setup.
No users are created automatically. An empty database shows an explanation and
can be refreshed after the registration feature creates accounts.

## Configuration

Set environment variables in the server terminal before starting it. The existing
local connection settings are kept as defaults.

```powershell
$env:WHATSAPP_DB_URL = 'jdbc:mysql://localhost:3306/app_whatsapp'
$env:WHATSAPP_DB_USER = 'root'
$env:WHATSAPP_DB_PASSWORD = '<your MySQL password>'
```

Java system properties `whatsapp.db.url`, `whatsapp.db.user`, and
`whatsapp.db.password` can override these settings. Socket settings are
`CHAT_SERVER_HOST` (client, default `127.0.0.1`), `CHAT_SERVER_BIND` (server,
default `127.0.0.1`), and `CHAT_SERVER_PORT` (both, default `5000`). Matching
properties are `chat.server.host`, `chat.server.bind`, and `chat.server.port`.

If the server is unavailable, the client displays an error and can reconnect with
**Connect** after the server starts. Each client window selects one user per
connection. Restart the window to choose another user.

## Scope

- Database models: users, contacts, conversations, members, messages,
  attachments, and calls, with enums matching the SQL schema.
- Connected UI: contacts, direct conversations, recent message history, live
  text messages, and the selected user's profile.
- History loads the latest 200 messages; text messages allow up to 10,000
  characters. New messages are routed only to that conversation's members.
- Group creation, attachment transfer, calls, and delivery/read receipts are
  not implemented in this step. Their existing screens/models remain available
  for later work.

## Verification

```powershell
mvn test
```

To include real MySQL and native JavaFX checks:

```powershell
$env:WHATSAPP_TEST_DB_PASSWORD = '<your MySQL password>'
$env:WHATSAPP_TEST_UI = 'true'
mvn test
```

The database tests create and remove their own uniquely named
`codex_whatsapp_test_...` database; they do not write to `app_whatsapp`. The test
account needs permission to create and drop that temporary database. Optional
test connection settings are `WHATSAPP_TEST_DB_HOST`, `WHATSAPP_TEST_DB_PORT`, and
`WHATSAPP_TEST_DB_USER`. JavaFX checks load and lay out the screens without
opening a window. Integration and JavaFX tests are skipped when their respective
environment variables are absent.
