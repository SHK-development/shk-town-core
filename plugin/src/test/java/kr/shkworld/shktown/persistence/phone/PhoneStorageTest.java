package kr.shkworld.shktown.persistence.phone;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 연락처·차단·문자 보관 한도와 기간 (contacts.md CONTACTS-REQ-001~004). */
class PhoneStorageTest {
    private final PhoneStorage storage = new PhoneStorage();
    private final UUID me = UUID.randomUUID();
    private final UUID friend = UUID.randomUUID();
    private JdbcDataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        storage.initialize(db);
    }

    @Test
    void contactsAreLimitedAndBlockingHidesUntilUnblocked() throws Exception {
        try (Connection c = db.getConnection()) {
            assertEquals(PhoneStorage.Add.ADDED, storage.addContact(c, me, friend, 2, 1));
            assertEquals(PhoneStorage.Add.ALREADY, storage.addContact(c, me, friend, 2, 2));
            assertEquals(PhoneStorage.Add.ADDED, storage.addContact(c, me, UUID.randomUUID(), 2, 3));
            assertEquals(PhoneStorage.Add.FULL, storage.addContact(c, me, UUID.randomUUID(), 2, 4));

            assertTrue(storage.block(c, me, friend, 5));
            assertFalse(storage.block(c, me, friend, 6));
            assertTrue(storage.blocked(c, me, friend));
            assertFalse(storage.blocked(c, friend, me));
            // 차단한 사람은 지울 수도, 다시 추가할 수도 없다 (차단 해제로 돌아온다)
            assertFalse(storage.removeContact(c, me, friend));
            assertEquals(PhoneStorage.Add.BLOCKED, storage.addContact(c, me, friend, 5, 7));
            // 차단은 연락처 수에서 빠진다
            assertEquals(PhoneStorage.Add.ADDED, storage.addContact(c, me, UUID.randomUUID(), 2, 8));

            assertTrue(storage.unblock(c, me, friend));
            assertFalse(storage.blocked(c, me, friend));
            assertTrue(storage.removeContact(c, me, friend));
            // 연락처에 없던 사람도 차단할 수 있다
            var stranger = UUID.randomUUID();
            assertTrue(storage.block(c, me, stranger, 9));
            assertTrue(storage.contacts(c, me).contains(new PhoneStorage.Contact(stranger, true)));
        }
    }

    @Test
    void storedMessagesAreCappedPerReceiverOldestFirst() throws Exception {
        try (Connection c = db.getConnection()) {
            for (int i = 1; i <= 5; i++) {
                storage.send(c, friend, me, "m" + i, i, 3);
            }
            storage.send(c, me, friend, "other", 9, 3);

            var kept = storage.recent(c, me, 10).stream().map(PhoneStorage.Message::body).toList();
            assertEquals(List.of("m5", "m4", "m3"), kept);
            assertEquals(1, storage.recent(c, friend, 10).size());
        }
    }

    @Test
    void readingMarksOnlyOwnMessagesAndPurgeRemovesOld() throws Exception {
        try (Connection c = db.getConnection()) {
            long first = storage.send(c, friend, me, "old", 100, 100);
            storage.send(c, friend, me, "new", 200, 100);
            long theirs = storage.send(c, me, friend, "x", 200, 100);
            assertEquals(2, storage.unread(c, me));

            var unread = storage.unreadOldest(c, me, 1);
            assertEquals("old", unread.get(0).body());
            // 남의 문자 ID를 섞어도 받는 사람 것만 읽음 처리
            storage.markRead(c, me, List.of(first, theirs), 300);
            assertEquals(1, storage.unread(c, me));
            assertEquals(2, storage.count(c, me), "보관 수는 읽은 문자도 센다");
            assertEquals(1, storage.unread(c, friend));
            assertTrue(storage.recent(c, me, 10).stream().anyMatch(m -> m.body().equals("old") && m.read()));

            assertEquals(1, storage.purge(c, 150));
            assertEquals(List.of("new"), storage.recent(c, me, 10).stream().map(PhoneStorage.Message::body).toList());
        }
    }
}
