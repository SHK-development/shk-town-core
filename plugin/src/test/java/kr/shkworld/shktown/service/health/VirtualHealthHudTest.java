package kr.shkworld.shktown.service.health;

import org.bukkit.GameMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VirtualHealthHudTest {
    @Test
    void creativeAndSpectatorDoNotShowTheVitals() {
        assertTrue(VirtualHealthHud.visibleIn(GameMode.SURVIVAL));
        assertTrue(VirtualHealthHud.visibleIn(GameMode.ADVENTURE));
        assertFalse(VirtualHealthHud.visibleIn(GameMode.CREATIVE));
        assertFalse(VirtualHealthHud.visibleIn(GameMode.SPECTATOR));
    }
}
