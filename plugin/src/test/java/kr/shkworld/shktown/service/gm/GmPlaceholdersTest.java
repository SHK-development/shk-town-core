package kr.shkworld.shktown.service.gm;

import kr.shkworld.shktown.core.gm.GmLookups;
import kr.shkworld.shktown.core.gm.GmSnapshot;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 보안: %shktown_gm_*% 값은 조회를 연 GM 본인이 지금 shktown.gm을 가졌을 때만 나간다. */
class GmPlaceholdersTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String PERMISSION = "shktown.gm";

    private final GmLookups lookups = new GmLookups();
    private final GmPlaceholders placeholders = new GmPlaceholders(lookups, PERMISSION, SEOUL, () -> 1_000L);
    private final UUID gm = UUID.randomUUID();
    private final UUID otherGm = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();

    @BeforeEach
    void open() {
        var snapshot = new GmSnapshot(true, OptionalLong.of(0), OptionalLong.of(1_234_567), OptionalLong.empty(),
                OptionalLong.empty(), OptionalLong.empty(), Map.of(), Map.of(), 0, 0, List.of(), "", "", Map.of(),
                Set.of());
        var ticket = lookups.begin(gm);
        lookups.complete(gm, ticket, new GmLookups.Lookup(target, "대상", snapshot, 1_000L));
    }

    /** 권한 보유 여부와 이름을 가진 접속 중 플레이어 (OfflinePlayer로도 쓴다). */
    private static Player online(UUID id, boolean holdsPermission) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getPlayer" -> proxy;
                    case "hasPermission" -> holdsPermission && PERMISSION.equals(args[0]);
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    case "toString" -> "player-" + id;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** 접속 중이 아닌 플레이어: getPlayer()가 null이라 권한을 확인할 수 없다. */
    private static org.bukkit.OfflinePlayer offline(UUID id) {
        return (org.bukkit.OfflinePlayer) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[]{org.bukkit.OfflinePlayer.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getPlayer" -> null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void ownerWithPermissionSeesValues() {
        var viewer = online(gm, true);

        assertEquals("1,234,567", placeholders.placeholder(viewer, "gm_balance"));
        assertEquals("대상", placeholders.placeholder(viewer, "gm_target"));
        assertEquals("true", placeholders.placeholder(viewer, "gm_loaded"));
    }

    @Test
    void otherGmGetsEmptyEvenWithPermission() {
        var viewer = online(otherGm, true);

        assertEquals("", placeholders.placeholder(viewer, "gm_balance"));
        assertEquals("", placeholders.placeholder(viewer, "gm_target"));
        assertEquals("false", placeholders.placeholder(viewer, "gm_loaded"));
    }

    @Test
    void ownerWhoLostPermissionGetsEmpty() {
        var viewer = online(gm, false);

        assertEquals("", placeholders.placeholder(viewer, "gm_balance"));
        assertEquals("", placeholders.placeholder(viewer, "gm_target_uuid"));
    }

    @Test
    void offlineViewerAndConsoleGetEmpty() {
        assertEquals("", placeholders.placeholder(offline(gm), "gm_balance"));
        assertEquals("", placeholders.placeholder(null, "gm_balance"));
    }

    @Test
    void unknownKeyAndForeignPrefixAreEmpty() {
        var viewer = online(gm, true);

        assertEquals("", placeholders.placeholder(viewer, "gm_unknown"));
        assertEquals("", placeholders.placeholder(viewer, "premium_status"));
    }

    @Test
    void clearedLookupGivesNothingToTheOwner() {
        lookups.clear(gm);

        assertEquals("", placeholders.placeholder(online(gm, true), "gm_balance"));
    }
}
