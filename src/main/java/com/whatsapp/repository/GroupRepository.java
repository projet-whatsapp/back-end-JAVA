package com.whatsapp.repository;

import com.whatsapp.model.GroupEdit;
import java.sql.*;
import java.util.*;

/** Metadata only. Messages, uploads and membership use the normal conversation tables. */
public final class GroupRepository {
    private final ChatRepository chat;

    public GroupRepository(ChatRepository chat) { this.chat = chat; }

    public record Change(long id, Set<Long> notifyUsers) {}

    public Change save(long actor, GroupEdit edit, boolean leave) throws SQLException {
        chat.ensureWorkspace();
        long id = edit.conversationId();
        try (Connection db = chat.connections().open()) {
            db.setAutoCommit(false);
            try {
                long admin = actor;
                Set<Long> before = new TreeSet<>();
                if (id == 0 && !leave) {
                    try (var s = db.prepareStatement("INSERT INTO conversations () VALUES ()", Statement.RETURN_GENERATED_KEYS)) {
                        s.executeUpdate();
                        try (var keys = s.getGeneratedKeys()) {
                            if (!keys.next()) throw new SQLException("Group creation failed.");
                            id = keys.getLong(1);
                        }
                    }
                } else {
                    try (var s = db.prepareStatement("SELECT created_by FROM `groups` WHERE id=? FOR UPDATE")) {
                        s.setLong(1, id);
                        try (var rs = s.executeQuery()) {
                            if (!rs.next()) throw new IllegalArgumentException("Group not found.");
                            admin = rs.getLong(1);
                        }
                    }
                    try (var s = db.prepareStatement("SELECT user_id FROM conversation_members WHERE conversation_id=? FOR UPDATE")) {
                        s.setLong(1, id);
                        try (var rs = s.executeQuery()) { while (rs.next()) before.add(rs.getLong(1)); }
                    }
                    if (!before.contains(actor) || (!leave && admin != actor))
                        throw new IllegalArgumentException("Only the group administrator can edit this group.");
                    if (!leave && !before.equals(edit.originalMembers()))
                        throw new IllegalArgumentException("Membership changed. Reopen the group to edit it.");
                }
                Set<Long> after = new TreeSet<>(before);
                if (leave) {
                    after.remove(actor);
                    if (admin == actor && !after.isEmpty())
                        execute(db, "UPDATE `groups` SET created_by=? WHERE id=?", after.iterator().next(), id);
                } else {
                    String name = Objects.toString(edit.name(), "").strip();
                    String about = Objects.toString(edit.description(), "").strip();
                    if (name.isBlank() || name.length() > 80 || about.length() > 500)
                        throw new IllegalArgumentException("Use a name of 1–80 characters and a description up to 500 characters.");
                    if (edit.avatar() != null && !edit.avatar().isBlank())
                        throw new IllegalArgumentException("This database does not support group photos. Save without a photo.");
                    if (edit.members() == null || edit.members().stream().anyMatch(Objects::isNull))
                        throw new IllegalArgumentException("Invalid participants.");
                    after = new TreeSet<>(edit.members());
                    after.add(actor);
                    if (after.size() < 2 || after.size() > 100)
                        throw new IllegalArgumentException("Select 1 to 99 other participants.");
                    // Group metadata shares the conversation's generated ID.
                    boolean creating = edit.conversationId() == 0;
                    try (var s = db.prepareStatement(creating
                            ? "INSERT INTO `groups` (name,description,id,created_by) VALUES (?,?,?,?)"
                            : "UPDATE `groups` SET name=?, description=? WHERE id=?")) {
                        s.setString(1, name);
                        s.setString(2, about);
                        s.setLong(3, id);
                        if (creating) s.setLong(4, actor);
                        s.executeUpdate();
                    }
                }
                for (long member : before) if (!after.contains(member))
                    execute(db, "DELETE FROM conversation_members WHERE conversation_id=? AND user_id=?", id, member);
                for (long member : after) if (!before.contains(member)) {
                    if (member != actor) {
                        try (var s = db.prepareStatement("SELECT 1 FROM contacts WHERE user_id=? AND contact_user_id=?")) {
                            s.setLong(1, actor);
                            s.setLong(2, member);
                            try (var rs = s.executeQuery()) {
                                if (!rs.next()) throw new IllegalArgumentException("New participants must be contacts.");
                            }
                        }
                    }
                    execute(db, "INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?)", id, member);
                }
                try (var s = db.prepareStatement("UPDATE conversations SET updated_at=CURRENT_TIMESTAMP WHERE id=?")) {
                    s.setLong(1, id);
                    s.executeUpdate();
                }
                db.commit();
                before.addAll(after);
                return new Change(id, before);
            } catch (SQLException | RuntimeException e) {
                db.rollback();
                throw e;
            }
        }
    }

    private static void execute(Connection db, String sql, long a, long b) throws SQLException {
        try (var s = db.prepareStatement(sql)) {
            s.setLong(1, a);
            s.setLong(2, b);
            s.executeUpdate();
        }
    }
}
