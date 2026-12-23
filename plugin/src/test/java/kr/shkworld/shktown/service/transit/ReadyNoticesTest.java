package kr.shkworld.shktown.service.transit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

class ReadyNoticesTest {
    private final Map<String, Integer> left = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final Player player = player(UUID.randomUUID());
    private final ReadyNotices notices = new ReadyNotices(null, List.of(cooldown("기차"), cooldown("택시")));

    private ReadyNotices.Cooldown cooldown(String name) {
        return new ReadyNotices.Cooldown(who -> left.getOrDefault(name, 0), who -> sent.add(name));
    }

    @Test
    void tellsOnceWhenTheCooldownEnds() {
        left.put("기차", 1);
        notices.check(player);
        assertEquals(List.of(), sent);
        left.put("기차", 0);
        notices.check(player);
        notices.check(player);
        assertEquals(List.of("기차"), sent);
    }

    @Test
    void staysQuietWithoutACooldown() {
        notices.check(player);
        assertEquals(List.of(), sent);
    }

    @Test
    void eachCooldownIsToldSeparately() {
        left.put("기차", 5);
        left.put("택시", 9);
        notices.check(player);
        left.put("기차", 0);
        notices.check(player);
        assertEquals(List.of("기차"), sent);
        left.put("택시", 0);
        notices.check(player);
        assertEquals(List.of("기차", "택시"), sent);
    }

    @Test
    void cooldownThatEndedWhileOfflineIsNotTold() {
        left.put("기차", 5);
        notices.check(player);
        notices.onQuit(new PlayerQuitEvent(player, net.kyori.adventure.text.Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        left.put("기차", 0);
        notices.check(player);
        assertEquals(List.of(), sent);
    }

    private static Player player(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> {
            if (method.getName().equals("getUniqueId")) {
                return id;
            }
            throw new UnsupportedOperationException(method.getName());
        });
    }
}
