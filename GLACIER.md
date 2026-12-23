# Glacier Blue desktop UI

## Running the application

Use JDK 21 and Maven with the existing MySQL database. Follow [the server configuration](README.md#configuration) and start each command in a separate PowerShell terminal at the repository root.

```powershell
mvn javafx:run "-Djavafx.mainClass=com.whatsapp.ServerLauncher"
```

```powershell
mvn javafx:run
```

## Phase 2

Restart the server and clients together. The first conversation request runs [workspace.sql](src/main/resources/db/workspace.sql) once per server instance. The database user needs permission to create tables. This additive setup uses the configured chat database. Testing used separate disposable MySQL schemas.

### Chats and contact details

- Search by name or filter recent chats. Right-click a row to pin or favorite it for the current session. Unread totals cover direct chats because the existing group receipt is shared among recipients. Previews and timestamps come from conversation data. Pictures use embedded image data when available and deterministic initials otherwise.
- Open a conversation with at least 1050 pixels of workspace width to see details beside it. Close details to give the center column that space. The preference lasts through navigation until the account changes. At narrower widths the info action temporarily replaces the list. The avatar or name opens details. The info panel scrolls independently.
- The magnifier opens search over loaded history. Use previous, next or Enter to jump and Escape to close. Shared photos, videos, files, links and recordings have separate sections. History contains the latest 200 visible messages plus new session traffic.
- Hover over a bubble or use its keyboard-focusable controls or context menu to copy, save an attachment or delete. Photos use a rounded mask and a compact download action. The composer supports attachments, emoji, multiline drafts, Ctrl+Enter, optional Enter to send, recording, preview and cancellation. Connection controls remain under Settings and Advanced.
- JavaFX SliderSkin extends the track at each end by the first background fill's horizontal corner radius. The previous 999-pixel radius let the rendered track escape a correctly sized slider. The radius is now 2 pixels. The player has a bounded width of 142–260 pixels and a flexible inner timeline. Position and duration sit below the slider. A regression test measures the actual track against its slider with multiple recordings and five window widths.

### Groups and calls

Open Groups to search and browse cards or create a group. Pick contacts, choose an optional photo and enter a name and description. A JPEG thumbnail travels with the group metadata. New participants must be the administrator's contacts. Membership changes use the usual conversation table. The administrator can update information and add or remove members. Everyone can leave. If the administrator leaves, the remaining member with the lowest user ID becomes administrator. Existing multi-member conversations without group metadata remain readable with no invented administrator.

Group chats show sender identity, names, membership and shared items in the same workspace. Use the card menu or Manage group in details for the roster editor. Calls from a group let you pick **one** other member. Both callers see the collapsible chat and participant tabs on the left, with video, local preview and controls on the right. Text sent there goes to the entire group. A group ID is checked against both memberships before it is included in a call invitation.

The WebRTC controller owns one remote peer and one remote view. Simultaneous multiparty media would need multiple negotiated tracks or a conferencing service. The current app has no remote microphone telemetry, active-speaker detection or gallery. Local controls use actual media state. Direct calls keep their original layout.

### Deletion and permissions

The prior client sent just a message ID and the server could physically delete without sending an event. The server now verifies a signed-in account, locks the message, derives its conversation, checks any supplied conversation ID and validates membership. Only the sender may delete for everyone. The private hide operation is available to either party. Development account selection cannot authorize these mutations or group edits.

- Delete for me writes a per-user visibility record and sends an event only to that user's sessions. The history and latest preview exclude hidden messages.
- Delete for everyone removes the body and attachment references in the same transaction as the deletion marker. Member sessions receive an event after commit. The original ID, sender and timestamp remain for the muted placeholder. The voice storage cleanup policy still applies. Ordinary upload files and previously downloaded or cached copies are outside the scope of this deletion. It does not revoke an existing file copy or storage key.
- A rejected request leaves the message in place. Newer history requests supersede stale ones after deletion.

### Phase 2 files

Paths below are relative to the repository root.

| Area | Changed files |
| --- | --- |
| JavaFX controllers under `src/main/java/com/whatsapp/controller` | `MessagesController.java`, `MainViewController.java`, `CallsController.java`, new `GroupsController.java` |
| Components under `src/main/java/com/whatsapp/ui` | `VoiceMessageView.java`, `MessageBubble.java`, `Avatars.java` |
| Layouts under `src/main/resources/com/whatsapp/view` | `screens/messages-view.fxml`, `screens/groups-view.fxml`, `screens/calls-view.fxml`, `screens/welcome-view.fxml`, `styles/app.css` |
| Models under `src/main/java/com/whatsapp/model` | `Conversation.java` carries group metadata, roster, preview and unread count. `Message.java` supports redaction. New `GroupEdit.java` carries group edits. |
| Services under `src/main/java/com/whatsapp` | `client/ChatClient.java` adds commands, session checks and an injectable media port for tests. `server/ClientHandler.java` validates edits, publishes scoped events and uses the chat connection provider for related repositories. |
| Storage under `src/main/java/com/whatsapp/repository` | New `GroupRepository.java` coordinates group membership transactions. `ChatRepository.java` supplies roster and previews, distinguishes two-person groups from direct chats and filters history. `MessageRepository.java` handles both deletion scopes. |
| Schema | New `src/main/resources/db/workspace.sql` adds `chat_groups`, `deleted_messages` and `hidden_messages`. |
| Tests under `src/test/java/com/whatsapp` | `ui/FxmlSmokeTest.java` and `integration/AuthIntegrationTest.java`. The registration test now checks the existing return-to-login behavior, including rejection of unauthenticated requests and online status after login. |
| Documentation | `README.md`, `GLACIER.md` |

### Verification

Use the environment variables in [README](README.md#verification) and run `mvn test`. The tests create isolated schemas and use loopback sockets. Native JavaFX snapshots are generated under `target/ui-previews` with test fixtures. They are removed by Maven clean.

- [Contact details](target/ui-previews/details-1366x768.png), [group messages and voice notes](target/ui-previews/group-voice.png), [directory](target/ui-previews/group-directory.png), [editor](target/ui-previews/group-editor.png) and [meeting layout](target/ui-previews/meeting.png).
- Native tests cover FXML, CSS layout, resizing, panel visibility, group search, meeting layout, photo containment and redaction, plus silent WAV playback, seeking and pause. The sign-in and create-account views, controllers and shared tokens were preserved. The four before and after authentication PNGs at 850×550 and 1100×720 had identical SHA-256 hashes.
- Multi-client tests cover group creation, admin permissions, membership changes and transfer, call signaling, group text while the call is accepted, private hides, sender deletion, rejection of invalid requests, events, reconnects and voice transfer. A stored image was downloaded and compared byte for byte using a temporary media server.
- Live camera, microphone, peer media quality, video decoding, manual file pickers, physical recording and visual timing of transitions were not verified. The user model does not supply biographies, per-chat mute or privacy preferences, reactions, typed replies or live typing. Those controls are omitted.

## Original Glacier Blue implementation notes

## Files and architecture

New files

- `src/main/java/com/whatsapp/ui/MessageBubble.java` renders text, attachment and voice rows, date separators, actual receipts and message actions.
- `src/main/resources/com/whatsapp/view/components/auth-intro.fxml` supplies the responsive visual panel shared by login and registration.
- `GLACIER.md` records implementation decisions and verification.

Modified files under `src/main/java/com/whatsapp/`

- `controller/MainViewController.java` and `controller/SidebarController.java` coordinate cached screens, settings, call handoff and restoration.
- `controller/MessagesController.java` manages search, contact selection, account-scoped previews, details, composer state, attachment presentation, viewing and scrolling. Contact selection now uses a ListView with the original contactSelector ID.
- `controller/CallsController.java` adds directory search, local call history, filtering and minimize navigation around the existing call lifecycle.
- `controller/LoginController.java` and `controller/SignupController.java` collapse the visual panel below 960 px.
- `controller/ProfileController.java` restores saved values on discard. `controller/WelcomeViewController.java` updates the greeting with the current account.
- `ui/Motion.java` provides reusable press feedback. `ui/VoiceMessageView.java` displays the existing seek slider.

Modified files under `src/main/resources/com/whatsapp/view/`

- `styles/tokens.css` defines the default light root palette, semantic colors and component aliases. The `.root.dark` selector overrides colors in place. `styles/app.css` shares control, typography, elevation, focus, card, call and messaging styles across both themes.
- `components/sidebar.fxml` adds Settings.
- `screens/messages-view.fxml` contains the responsive workspace, contact and settings overlays, details panel and composer.
- `screens/calls-view.fxml` adds the session history and minimize control while retaining video views, local preview, incoming and active call controls.
- `screens/login-view.fxml`, `screens/signup-view.fxml`, `screens/welcome-view.fxml`, `screens/groups-view.fxml` and `screens/profile-view.fxml` update account screens, navigation copy and group availability.

Other modified files are `README.md` and `src/test/java/com/whatsapp/ui/FxmlSmokeTest.java`.
