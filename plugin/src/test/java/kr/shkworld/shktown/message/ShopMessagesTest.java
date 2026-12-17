package kr.shkworld.shktown.message;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 기관 물품 상점 문구. AgencyShop은 문구 키를 "{접두사}.{이름}"으로 조립하므로 정적 검사({@link MessagePlaceholdersTest})가 건너뛴다.
 * 코드가 쓰는 이름이 시청·119 두 접두사에 모두 있고, 같은 이름의 두 문구가 같은 자리표시자를 쓰는지 확인한다.
 */
class ShopMessagesTest {
    private static final Pattern USED = Pattern.compile("(?:text|tell)[(](?:player, )?\"([a-z-]+)\"");
    private static final Pattern TAG = Pattern.compile("<([a-z]+)>");
    private static final Set<String> COLORS = Set.of("gold", "gray", "white", "yellow", "aqua");

    private static Set<String> placeholders(String template) {
        var found = new TreeSet<String>();
        var matcher = TAG.matcher(template);
        while (matcher.find()) {
            if (!COLORS.contains(matcher.group(1))) {
                found.add(matcher.group(1));
            }
        }
        return found;
    }

    @Test
    void everyNameTheShopUsesExistsForBothCityHallAndMedicalWithTheSamePlaceholders() throws IOException {
        var source = Files.readString(Path.of("src/main/java/kr/shkworld/shktown/listener/shop/AgencyShop.java"),
                StandardCharsets.UTF_8);
        var names = new TreeSet<String>();
        var matcher = USED.matcher(source);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        assertTrue(names.size() > 20, "사용 문구 이름을 찾지 못했다: " + names);
        var keys = Messages.defaults().keys();
        var missing = new TreeSet<String>();
        for (var name : names) {
            if (!keys.contains("medical-store." + name)) {
                missing.add("medical-store." + name);
            }
            // 반환 문구는 119만 쓴다 (시청 창고는 반환 없음)
            if (!keys.contains("cityhall." + name) && !name.startsWith("return-") && !name.equals("storage-return-hint")) {
                missing.add("cityhall." + name);
            }
        }
        assertEquals(new TreeSet<String>(), missing);
    }

    @Test
    void sharedKeysUseTheSamePlaceholdersInBothTexts() throws IOException {
        var yaml = YamlConfiguration.loadConfiguration(Files.newBufferedReader(
                Path.of("src/main/resources/messages.yml"), StandardCharsets.UTF_8));
        var differing = new TreeSet<String>();
        for (var key : yaml.getConfigurationSection("medical-store").getKeys(false)) {
            var cityHall = yaml.getString("cityhall." + key);
            if (cityHall != null && !placeholders(cityHall).equals(placeholders(yaml.getString("medical-store." + key)))) {
                differing.add(key);
            }
        }
        assertEquals(new TreeSet<String>(), differing);
    }
}
