package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.config.workbench.WorkbenchConfig;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.core.vitals.BuffSources;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 판정에 쓰는 성공률. 화면에는 숨기므로(config.yml ui.show-chances) 무엇이 더해지는지를 여기서 확인한다. */
class WorkbenchSuccessRateTest {
    private static final UUID PLAYER = UUID.randomUUID();

    private final ProfessionConfig woodworking = ProfessionConfig.load(LicenseType.WOODWORKING, bundled("woodworking.yml"));
    private final WorkbenchConfig benches = WorkbenchConfig.load(bundled("workbench.yml"));

    private static YamlConfiguration bundled(String name) {
        var stream = Objects.requireNonNull(WorkbenchSuccessRateTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static BuffLookup source(BuffEffect only, double percent) {
        return (player, effect) -> player.equals(PLAYER) && effect == only ? percent : 0;
    }

    private WorkbenchSession session(String station, ProfessionalGrade grade) {
        var placed = benches.stations().get(station);
        return new WorkbenchSession(PLAYER, placed, woodworking, null, null, grade);
    }

    @Test
    void 등급과_작업대와_버프와_장비_효과가_판정_성공률에_모두_더해진다() {
        var lumber = woodworking.recipe("lumber_e").orElseThrow();
        assertEquals(70, session("woodworking_basic", ProfessionalGrade.GRADE_3).successRate(lumber), 1e-9, "기본 70%");
        assertEquals(72, session("woodworking_basic", ProfessionalGrade.PRE_GRADE_2).successRate(lumber), 1e-9, "준2급 +2%p");

        double grade = 70 + woodworking.bonus(ProfessionalGrade.GRADE_2);
        var session = session("woodworking_improved", ProfessionalGrade.GRADE_2);
        assertEquals(grade + 2, session.successRate(lumber), 1e-9, "개선 가공대 +2%p");

        var buffs = new BuffSources();
        session.work(() -> WorkBuffs.of(buffs, PLAYER, LicenseType.WOODWORKING));
        buffs.add(source(BuffEffect.SUCCESS_PROCESS, 3));
        assertEquals(grade + 5, session.successRate(lumber), 1e-9, "음식 버프 +3%p");
        buffs.add(source(BuffEffect.SUCCESS_PROCESS, 1.5));
        assertEquals(grade + 6.5, session.successRate(lumber), 1e-9, "인첸트·개조가 붙은 장비 +1.5%p");
        buffs.add(source(BuffEffect.SUCCESS_SMELT, 50));
        assertEquals(grade + 6.5, session.successRate(lumber), 1e-9, "다른 직업의 성공률 버프는 더하지 않는다");
    }
}
