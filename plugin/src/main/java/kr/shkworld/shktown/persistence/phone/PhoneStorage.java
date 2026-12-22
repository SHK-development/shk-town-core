package kr.shkworld.shktown.persistence.phone;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 폰 연락처와 문자 (contacts.md CONTACTS-REQ-006). 연락처는 한쪽 방향 전화번호부이고, 차단도 같은 행에 둔다
 * (차단한 사람은 연락처 목록에 나오지 않는다).
 */
public final class PhoneStorage {
    public enum Add { ADDED, ALREADY, FULL, BLOCKED }

    public record Contact(UUID contact, boolean blocked) {}

    public record Message(long id, UUID sender, String body, long createdAt, boolean read) {}

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/phone_contacts.sql", "/db/phone_messages.sql"));
    }

    /** @param max 차단하지 않은 연락처 최대 수 */
    public Add addContact(Connection c, UUID owner, UUID contact, int max, long now) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT blocked FROM phone_contacts WHERE owner_uuid = ? AND contact_uuid = ?")) {
            statement.setString(1, owner.toString());
            statement.setString(2, contact.toString());
            try (var rows = statement.executeQuery()) {
                if (rows.next()) {
                    return rows.getBoolean(1) ? Add.BLOCKED : Add.ALREADY;
                }
            }
        }
        try (var statement = c.prepareStatement(
                "SELECT COUNT(*) FROM phone_contacts WHERE owner_uuid = ? AND blocked = FALSE")) {
            statement.setString(1, owner.toString());
            try (var rows = statement.executeQuery()) {
                rows.next();
                if (rows.getInt(1) >= max) {
                    return Add.FULL;
                }
            }
        }
        try (var statement = c.prepareStatement("""
                INSERT IGNORE INTO phone_contacts (owner_uuid, contact_uuid, blocked, created_at)
                VALUES (?, ?, FALSE, ?)""")) {
            statement.setString(1, owner.toString());
            statement.setString(2, contact.toString());
            statement.setLong(3, now);
            return statement.executeUpdate() == 1 ? Add.ADDED : Add.ALREADY;
        }
    }

    /** 차단하지 않은 연락처만 지운다 (차단은 {@link #unblock}으로 푼다). */
    public boolean removeContact(Connection c, UUID owner, UUID contact) throws SQLException {
        try (var statement = c.prepareStatement(
                "DELETE FROM phone_contacts WHERE owner_uuid = ? AND contact_uuid = ? AND blocked = FALSE")) {
            statement.setString(1, owner.toString());
            statement.setString(2, contact.toString());
            return statement.executeUpdate() == 1;
        }
    }

    /** @return 새로 차단했으면 true, 이미 차단돼 있으면 false */
    public boolean block(Connection c, UUID owner, UUID contact, long now) throws SQLException {
        try (var statement = c.prepareStatement("""
                INSERT IGNORE INTO phone_contacts (owner_uuid, contact_uuid, blocked, created_at)
                VALUES (?, ?, TRUE, ?)""")) {
            statement.setString(1, owner.toString());
            statement.setString(2, contact.toString());
            statement.setLong(3, now);
            if (statement.executeUpdate() == 1) {
                return true;
            }
        }
        return setBlocked(c, owner, contact, true);
    }

    /** 차단을 풀면 연락처 목록으로 돌아온다. 차단돼 있지 않았으면 false. */
    public boolean unblock(Connection c, UUID owner, UUID contact) throws SQLException {
        return setBlocked(c, owner, contact, false);
    }

    private boolean setBlocked(Connection c, UUID owner, UUID contact, boolean blocked) throws SQLException {
        try (var statement = c.prepareStatement("""
                UPDATE phone_contacts SET blocked = ?
                WHERE owner_uuid = ? AND contact_uuid = ? AND blocked = ?""")) {
            statement.setBoolean(1, blocked);
            statement.setString(2, owner.toString());
            statement.setString(3, contact.toString());
            statement.setBoolean(4, !blocked);
            return statement.executeUpdate() == 1;
        }
    }

    /** 차단 포함 전체, 추가한 순서. */
    public List<Contact> contacts(Connection c, UUID owner) throws SQLException {
        var result = new ArrayList<Contact>();
        try (var statement = c.prepareStatement(
                "SELECT contact_uuid, blocked FROM phone_contacts WHERE owner_uuid = ? ORDER BY created_at, contact_uuid")) {
            statement.setString(1, owner.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(new Contact(UUID.fromString(rows.getString(1)), rows.getBoolean(2)));
                }
            }
        }
        return result;
    }

    /** receiver가 sender를 차단했는가. */
    public boolean blocked(Connection c, UUID receiver, UUID sender) throws SQLException {
        try (var statement = c.prepareStatement("""
                SELECT 1 FROM phone_contacts WHERE owner_uuid = ? AND contact_uuid = ? AND blocked = TRUE""")) {
            statement.setString(1, receiver.toString());
            statement.setString(2, sender.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * 문자를 보관하고, 받는 사람의 문자가 {@code maxStored}개를 넘으면 오래된 것부터 지운다.
     *
     * @return 새 문자 ID
     */
    public long send(Connection c, UUID sender, UUID receiver, String body, long now, int maxStored)
            throws SQLException {
        long id;
        try (var statement = c.prepareStatement("""
                INSERT INTO phone_messages (sender_uuid, receiver_uuid, body, created_at) VALUES (?, ?, ?, ?)""",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, sender.toString());
            statement.setString(2, receiver.toString());
            statement.setString(3, body);
            statement.setLong(4, now);
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
        }
        long oldestKept = -1;
        try (var statement = c.prepareStatement("""
                SELECT id FROM phone_messages WHERE receiver_uuid = ? ORDER BY id DESC LIMIT 1 OFFSET ?""")) {
            statement.setString(1, receiver.toString());
            statement.setInt(2, maxStored);
            try (var rows = statement.executeQuery()) {
                if (rows.next()) {
                    oldestKept = rows.getLong(1);
                }
            }
        }
        if (oldestKept >= 0) {
            try (var statement = c.prepareStatement(
                    "DELETE FROM phone_messages WHERE receiver_uuid = ? AND id <= ?")) {
                statement.setString(1, receiver.toString());
                statement.setLong(2, oldestKept);
                statement.executeUpdate();
            }
        }
        return id;
    }

    public int unread(Connection c, UUID receiver) throws SQLException {
        try (var statement = c.prepareStatement(
                "SELECT COUNT(*) FROM phone_messages WHERE receiver_uuid = ? AND read_at IS NULL")) {
            statement.setString(1, receiver.toString());
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    /** 보관 중인 받은 문자 수 (읽음 포함). */
    public int count(Connection c, UUID receiver) throws SQLException {
        try (var statement = c.prepareStatement("SELECT COUNT(*) FROM phone_messages WHERE receiver_uuid = ?")) {
            statement.setString(1, receiver.toString());
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    /** 읽지 않은 문자, 오래된 것부터. */
    public List<Message> unreadOldest(Connection c, UUID receiver, int limit) throws SQLException {
        return messages(c, """
                SELECT id, sender_uuid, body, created_at, read_at FROM phone_messages
                WHERE receiver_uuid = ? AND read_at IS NULL ORDER BY id LIMIT ?""", receiver, limit);
    }

    /** 받은 문자, 최근 것부터. */
    public List<Message> recent(Connection c, UUID receiver, int limit) throws SQLException {
        return messages(c, """
                SELECT id, sender_uuid, body, created_at, read_at FROM phone_messages
                WHERE receiver_uuid = ? ORDER BY id DESC LIMIT ?""", receiver, limit);
    }

    private List<Message> messages(Connection c, String sql, UUID receiver, int limit) throws SQLException {
        var result = new ArrayList<Message>();
        try (var statement = c.prepareStatement(sql)) {
            statement.setString(1, receiver.toString());
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(message(rows));
                }
            }
        }
        return result;
    }

    private static Message message(ResultSet rows) throws SQLException {
        rows.getLong(5);
        boolean read = !rows.wasNull();
        return new Message(rows.getLong(1), UUID.fromString(rows.getString(2)), rows.getString(3), rows.getLong(4), read);
    }

    /** 받는 사람의 문자만 읽음으로 표시한다. */
    public void markRead(Connection c, UUID receiver, List<Long> ids, long now) throws SQLException {
        try (var statement = c.prepareStatement(
                "UPDATE phone_messages SET read_at = ? WHERE id = ? AND receiver_uuid = ? AND read_at IS NULL")) {
            for (var id : ids) {
                statement.setLong(1, now);
                statement.setLong(2, id);
                statement.setString(3, receiver.toString());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    /** 보관 기간이 지난 문자를 지운다 (읽음 여부와 상관없이). */
    public int purge(Connection c, long before) throws SQLException {
        try (var statement = c.prepareStatement("DELETE FROM phone_messages WHERE created_at < ?")) {
            statement.setLong(1, before);
            return statement.executeUpdate();
        }
    }
}
