package kr.shkworld.shktown.core.credit;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CreditCardsTest {
    @Test
    void looksUpConfiguredCardsOnly() {
        var cards = new CreditCards(Map.of("shktown:sponsor_card_copper", 575L));
        assertEquals(575, cards.amount("shktown:sponsor_card_copper").orElseThrow());
        assertTrue(cards.amount("shktown:sponsor_card_iron").isEmpty());
    }

    @Test
    void rejectsBadEntries() {
        assertThrows(IllegalArgumentException.class, () -> new CreditCards(Map.of("sponsor_card_copper", 575L)));
        assertThrows(IllegalArgumentException.class, () -> new CreditCards(Map.of("shktown:a", 0L)));
        assertThrows(IllegalArgumentException.class, () -> new CreditCards(Map.of("shktown:a", CreditCards.MAX_AMOUNT + 1)));
    }
}
