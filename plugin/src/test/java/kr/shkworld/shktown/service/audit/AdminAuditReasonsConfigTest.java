package kr.shkworld.shktown.service.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 서버 config.yml에 admin-audit 구간이 없어도 JAR 기본 사유가 나온다 (QA 039/038 3회차 038-1·7·8, 039-C1). */
class AdminAuditReasonsConfigTest {
    private static YamlConfiguration shipped() {
        try (var in = AdminAuditReasonsConfigTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void oldServerFileWithoutTheSectionUsesTheJarDefaults() {
        var server = new YamlConfiguration();
        server.set("database.type", "sqlite");
        server.setDefaults(shipped());
        var reasons = AdminAudit.reasons(server);
        assertEquals(AdminAudit.reasons(shipped()), reasons);
        assertFalse(reasons.isEmpty(), "JAR 기본 사유 그룹");
        assertFalse(reasons.values().iterator().next().isEmpty(), "그룹마다 예시 사유");
    }

    @Test
    void serverFileSectionWins() {
        var server = new YamlConfiguration();
        server.set("admin-audit.reasons.default", List.of("운영 테스트"));
        server.setDefaults(shipped());
        assertEquals(java.util.Map.of("default", List.of("운영 테스트")), AdminAudit.reasons(server));
    }
}
