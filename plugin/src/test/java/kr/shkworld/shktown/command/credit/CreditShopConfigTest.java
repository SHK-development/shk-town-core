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

    @Test
    void invalidProductIsRejected() {
        var yaml = new YamlConfiguration();
        yaml.set("p.bad.name", "x");
        yaml.set("p.bad.price-cd", 0);
        yaml.set("p.bad.kind", "SLAUGHTER_PASSES");
        yaml.set("p.bad.amount", 1);
        assertThrows(IllegalArgumentException.class, () -> CreditShopCommands.parse(yaml.getConfigurationSection("p")));
        yaml.set("p.bad.price-cd", 10);
        yaml.set("p.bad.kind", "GOLD");
        assertThrows(IllegalArgumentException.class, () -> CreditShopCommands.parse(yaml.getConfigurationSection("p")));
    }
}
