package kr.shkworld.shktown.integration.ultimateshop.stock;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SelectedQuantitiesTest {

    @Test
    void clampsToInventoryRange() {
        assertEquals(0, SelectedQuantities.parse("0"));
        assertEquals(0, SelectedQuantities.parse("-5"));
        assertEquals(720, SelectedQuantities.parse("720"));
        assertEquals(720, SelectedQuantities.parse("999"));
    }

    @Test
    void fallsBackToZeroForNonNumbers() {
        assertEquals(0, SelectedQuantities.parse(""));
        assertEquals(0, SelectedQuantities.parse("%shkshop_qty%"));
        assertEquals(0, SelectedQuantities.parse("1.5"));
    }
}
