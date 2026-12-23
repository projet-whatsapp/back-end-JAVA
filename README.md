# WhatsApp desktop chat

Java 21 / JavaFX client with a MySQL-backed TCP chat server. Lombok generates the
accessors for the seven database models. The JavaFX client sends JSON commands
over a socket; only the server opens JDBC connections.

## Run locally

1. Use the existing `app_whatsapp` MySQL database. The repository includes a reference schema in `src/test/resources/db/app_whatsapp-schema.sql`.
2. Start MySQL and check the connection settings below.
3. Start the server in one terminal:

   ```powershell
   mvn javafx:run "-Djavafx.mainClass=com.whatsapp.ServerLauncher"
   ```

4. Start the desktop client in another terminal:

   ```powershell
   mvn javafx:run
   ```

5. Sign in or create an account. Use the compose icon beside **Chats** to
   find a contact or add one by username or phone. Select the contact and
   choose **Open chat**. Ctrl+Enter sends the message.
6. Open **Settings** from the gear in the sidebar for appearance, composer
   shortcuts and connection controls. The existing development account
   selector is under **Advanced**. The development command `SELECT_USER`
   bypasses authentication. Keep the default loopback binding and use it
   only in a trusted local development environment.

See [Glacier Blue](GLACIER.md) for UI changes, test instructions and limitations.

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
**Retry** after the server starts. Manual connection and refresh actions
are also available under **Settings**. Sign out from Profile to change accounts.

## Scope

- Database models: users, contacts, conversations, members, messages,
  attachments, and calls, with enums matching the SQL schema.
- Connected UI: contacts, direct conversations, recent message history, live
  text messages, and the selected user's profile.
- History loads the latest 200 messages; text messages allow up to 10,000
  characters. New messages are routed only to that conversation's members.
- The desktop client supports attachments, voice messages, delivery and read
  indicators, group creation and administration, private message hiding and
  synchronized deletion. Audio and video connect two people. Starting a call
  from a group also opens that group's shared chat for both callers.

Restart both server and client after updating. The server initializes three
additive tables from [workspace.sql](src/main/resources/db/workspace.sql) on
first conversation access. Use a database account with CREATE permission.
Sign in normally for group edits and deletion. See [Glacier Blue](GLACIER.md)
for behavior, limitations and verification.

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
