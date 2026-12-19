package kr.shkworld.shktown.core.gm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class GmLookupsTest {
    private final GmLookups lookups = new GmLookups();
    private final UUID gm = UUID.randomUUID();
    private final UUID otherGm = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    private static GmLookups.Lookup lookup(UUID target, String name) {
        return new GmLookups.Lookup(target, name, GmSnapshotTest.snapshot(), 1_000L);
    }

    @Test
    void ownerWithPermissionSeesTheLookup() {
        long ticket = lookups.begin(gm);
        lookups.complete(gm, ticket, lookup(target, "Steve"));

        assertEquals("Steve", lookups.viewable(gm, true).orElseThrow().targetName());
    }

    @Test
    void otherGmDoesNotSeeSomeoneElsesLookup() {
        long ticket = lookups.begin(gm);
        lookups.complete(gm, ticket, lookup(target, "Steve"));

        assertTrue(lookups.viewable(otherGm, true).isEmpty());
    }

    @Test
    void ownerWhoLostPermissionSeesNothing() {
        long ticket = lookups.begin(gm);
        lookups.complete(gm, ticket, lookup(target, "Steve"));

        assertTrue(lookups.viewable(gm, false).isEmpty());
    }

    @Test
    void noViewerSeesNothing() {
        long ticket = lookups.begin(gm);
        lookups.complete(gm, ticket, lookup(target, "Steve"));

        assertTrue(lookups.viewable(null, true).isEmpty());
        assertTrue(lookups.viewable(null, false).isEmpty());
    }

    @Test
    void newLookupReplacesTheOldOne() {
        lookups.complete(gm, lookups.begin(gm), lookup(target, "Steve"));
        lookups.complete(gm, lookups.begin(gm), lookup(UUID.randomUUID(), "Alex"));

        assertEquals("Alex", lookups.viewable(gm, true).orElseThrow().targetName());
        assertEquals(1, lookups.size());
    }

    @Test
    void lateResultOfAnOlderLookupIsDropped() {
        long first = lookups.begin(gm);
        long second = lookups.begin(gm);

        assertTrue(lookups.complete(gm, second, lookup(UUID.randomUUID(), "Alex")));
        assertFalse(lookups.complete(gm, first, lookup(target, "Steve")));
        assertEquals("Alex", lookups.viewable(gm, true).orElseThrow().targetName());
    }

    @Test
    void quitClearsTheLookup() {
        lookups.complete(gm, lookups.begin(gm), lookup(target, "Steve"));

        lookups.clear(gm);

        assertTrue(lookups.viewable(gm, true).isEmpty());
        assertEquals(0, lookups.size());
    }

    @Test
    void resultArrivingAfterQuitIsDropped() {
        long ticket = lookups.begin(gm);

        lookups.clear(gm);

        assertFalse(lookups.complete(gm, ticket, lookup(target, "Steve")));
        assertTrue(lookups.latest(gm).isEmpty());
    }

    @Test
    void clearingOneGmKeepsTheOthers() {
        lookups.complete(gm, lookups.begin(gm), lookup(target, "Steve"));
        lookups.complete(otherGm, lookups.begin(otherGm), lookup(target, "Steve"));

        lookups.clear(gm);

        assertTrue(lookups.viewable(otherGm, true).isPresent());
    }

    @Test
    void clearAllEmptiesEverything() {
        lookups.complete(gm, lookups.begin(gm), lookup(target, "Steve"));
        lookups.complete(otherGm, lookups.begin(otherGm), lookup(target, "Steve"));

        lookups.clearAll();

        assertEquals(0, lookups.size());
    }
}
