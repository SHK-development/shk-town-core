package kr.shkworld.shktown.core.common;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class QuickAccessTest {
    private static final List<String> REGISTERED = List.of("a", "b", "c", "d", "e");

    @Test
    void firstUseShowsRegistrationOrder() {
        assertEquals(List.of("a", "b", "c"), QuickAccess.EMPTY.arrange(REGISTERED, 3));
    }

    @Test
    void favoritesComeFirstThenRecentWithoutDuplicates() {
        var access = QuickAccess.EMPTY.toggleFavorite("d").toggleFavorite("b").used("a").used("d").used("c");

        assertEquals(List.of("d", "b", "c", "a"), access.arrange(REGISTERED, 5));
    }

    @Test
    void onceThereIsHistoryRemainingSlotsStayEmpty() {
        assertEquals(List.of("c"), QuickAccess.EMPTY.used("c").arrange(REGISTERED, 5));
    }

    @Test
    void favoritesWithoutHistoryStillFillWithRegistrationOrder() {
        assertEquals(List.of("c", "a", "b"), QuickAccess.EMPTY.toggleFavorite("c").arrange(REGISTERED, 3));
    }

    @Test
    void entriesNoLongerRegisteredAreSkipped() {
        var access = new QuickAccess(List.of("gone", "b"), List.of("removed", "a"));

        assertEquals(List.of("b", "a"), access.arrange(REGISTERED, 5));
    }

    @Test
    void favoriteOrderCanBeChangedAndToggledOff() {
        var access = QuickAccess.EMPTY.toggleFavorite("a").toggleFavorite("b").toggleFavorite("c");

        assertEquals(List.of("c", "a", "b"), access.moveFavorite("c", 0).favorites());
        assertEquals(List.of("b", "c", "a"), access.moveFavorite("a", 99).favorites());
        assertSame(access, access.moveFavorite("z", 0));
        assertEquals(List.of("a", "c"), access.toggleFavorite("b").favorites());
    }

    @Test
    void recentKeepsNewestFirstAndIsBounded() {
        var access = QuickAccess.EMPTY;
        for (int i = 0; i < QuickAccess.RECENT_LIMIT + 5; i++) {
            access = access.used("item" + i);
        }
        access = access.used("item10");

        assertEquals(QuickAccess.RECENT_LIMIT, access.recent().size());
        assertEquals("item10", access.recent().getFirst());
        assertEquals(1, access.recent().stream().filter("item10"::equals).count());
    }
}
