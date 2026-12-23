package kr.shkworld.shktown.command.credit;

import kr.shkworld.shktown.core.credit.CreditProduct;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 크레딧 상점 설정: 기본 config.yml의 상품표가 기획서 기본값과 같고, 잘못된 상품은 거부한다. */
class CreditShopConfigTest {
    @Test
    void bundledConfigMatchesPlanDefaults() throws IOException {
        var yaml = YamlConfiguration.loadConfiguration(Files.newBufferedReader(
                Path.of("src/main/resources/config.yml"), StandardCharsets.UTF_8));
        assertEquals(CreditProduct.defaults(), CreditShopCommands.parse(yaml.getConfigurationSection("credit-shop.products")));
    }

    /** 상점에서 파는 부활권이 실제로 쓰이는 아이템이어야 한다. */
    @Test
    void revivalProductIsTheItemEquipmentUses() throws IOException {
        var equipment = YamlConfiguration.loadConfiguration(Files.newBufferedReader(
                Path.of("src/main/resources/equipment.yml"), StandardCharsets.UTF_8));
        var product = CreditProduct.defaults().stream().filter(p -> p.key().equals("equipment_revival")).findFirst().orElseThrow();
        assertEquals(equipment.getString("revive-item"), product.itemId());
    }

    @Test
    void legacyPassesKindIsReadAsTheExtraTicketItem() {
        // 아이템화 전 설정(kind: SLAUGHTER_PASSES, item 없음)을 쓰는 서버도 도전권 아이템 상품으로 읽는다 (SLTITEM-REQ-006)
        var yaml = new YamlConfiguration();
        yaml.set("p.slaughter_pass_5.name", "도축 추가 도전권 5장");
        yaml.set("p.slaughter_pass_5.price-cd", 500);
        yaml.set("p.slaughter_pass_5.kind", "slaughter_passes");
        yaml.set("p.slaughter_pass_5.amount", 5);
        var products = CreditShopCommands.parse(yaml.getConfigurationSection("p"));
        assertEquals(new CreditProduct("slaughter_pass_5", "도축 추가 도전권 5장", 500,
                "shktown:slaughter_ticket_extra", 5, true), products.getFirst());
    }

    @Test
    void invalidProductIsRejected() {
        var yaml = new YamlConfiguration();
        yaml.set("p.bad.name", "x");
        yaml.set("p.bad.price-cd", 0);
        yaml.set("p.bad.kind", "ITEM");
        yaml.set("p.bad.item", "shktown:a");
        yaml.set("p.bad.amount", 1);
        assertThrows(IllegalArgumentException.class, () -> CreditShopCommands.parse(yaml.getConfigurationSection("p")));
        yaml.set("p.bad.price-cd", 10);
        yaml.set("p.bad.kind", "GOLD");
        assertThrows(IllegalArgumentException.class, () -> CreditShopCommands.parse(yaml.getConfigurationSection("p")));
    }
}
