package kr.shkworld.shktown.config.cityhall;

import kr.shkworld.shktown.config.civil.CivilConfig;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** config.yml cityhall.taxi (CITYHALL-REQ-016): 기본 꺼짐, 운영값 설정, 택시권 ID 정합, 잘못된 설정 거절, 확정 문구. */
class CityHallTaxiSettingsTest {
    private static YamlConfiguration load(String name) throws Exception {
        try (var in = Objects.requireNonNull(CityHallTaxiSettingsTest.class.getClassLoader().getResourceAsStream(name))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    private static CityHallTaxiSettings shipped() throws Exception {
        return CityHallTaxiSettings.parse(load("config.yml").getConfigurationSection("cityhall.taxi"));
    }

    private static String plain(Component component) {
        var out = new StringBuilder();
        append(component, out);
        return out.toString();
    }

    private static void append(Component component, StringBuilder out) {
        if (component instanceof TextComponent text) {
            out.append(text.content());
        }
        component.children().forEach(child -> append(child, out));
    }

    @Test
    void shippedTaxiIsOffByDefaultWithTemporaryValues() throws Exception {
        var settings = shipped();
        assertFalse(settings.enabled(), "택시권 CraftEngine 아이템과 대기구역이 정해지기 전에는 꺼 둔다");
        assertEquals("shktown:cityhall_taxi_ticket", settings.ticketItem());
        assertEquals(5_000, settings.cooldownMillis(), "[임시] 쿨다운 5초");
        assertEquals(3, settings.searchRange());
    }

    @Test
    void missingSectionMeansOff() {
        assertFalse(CityHallTaxiSettings.parse(null).enabled());
    }

    @Test
    void ticketIsTheShopProductAndIsAnOffDutyOwnInventoryItem() throws Exception {
        // 목적: 사용하는 아이템과 상점이 파는 아이템이 같고, 퇴근 회수·본인 인벤토리 전용에 들어 있다 (거래·보관 방지).
        var config = load("config.yml");
        assertEquals(shipped().ticketItem(), config.getString("cityhall.shop.products.택시권.item"));
        var rules = CivilConfig.parse(load("civil-service.yml"));
        assertTrue(rules.ownInventoryOnlyItems().contains(shipped().ticketItem()));
    }

    @Test
    void operatorValuesComeFromTheConfig() throws Exception {
        var yaml = load("config.yml");
        yaml.set("cityhall.taxi.enabled", true);
        yaml.set("cityhall.taxi.cooldown-seconds", 30);
        yaml.set("cityhall.taxi.search-range", 6);
        yaml.set("cityhall.taxi.ticket-item", "shktown:other_ticket");
        var settings = CityHallTaxiSettings.parse(yaml.getConfigurationSection("cityhall.taxi"));
        assertTrue(settings.enabled());
        assertEquals(30_000, settings.cooldownMillis());
        assertEquals(6, settings.searchRange());
        assertEquals("shktown:other_ticket", settings.ticketItem());
    }

    @Test
    void invalidSettingsAreRejected() throws Exception {
        for (var change : List.<java.util.function.Consumer<YamlConfiguration>>of(
                y -> y.set("cityhall.taxi.cooldown-seconds", -1),
                y -> y.set("cityhall.taxi.search-range", -1),
                y -> y.set("cityhall.taxi.ticket-item", ""))) {
            var yaml = load("config.yml");
            change.accept(yaml);
            assertThrows(IllegalArgumentException.class,
                    () -> CityHallTaxiSettings.parse(yaml.getConfigurationSection("cityhall.taxi")));
        }
    }

    @Test
    void announcementIsTheConfirmedSpecText() {
        // 확정 문구 (cityhall.md CITYHALL-REQ-016)
        assertEquals("[시청] 홍길동 님이 시청 업무 수행을 위해 시청 대기구역으로 이동하였습니다.",
                plain(Messages.defaults().get("cityhall.taxi-announce", "player", "홍길동")));
    }

    @Test
    void refusalMessagesSayTheTicketIsKeptOrReturned() {
        var messages = Messages.defaults();
        assertTrue(plain(messages.get("cityhall.taxi-no-destination")).contains("그대로"));
        assertTrue(plain(messages.get("cityhall.taxi-cooldown", "seconds", 3)).contains("3초"));
        assertTrue(plain(messages.get("cityhall.taxi-no-safe-spot")).contains("돌려드렸습니다"));
    }
}
