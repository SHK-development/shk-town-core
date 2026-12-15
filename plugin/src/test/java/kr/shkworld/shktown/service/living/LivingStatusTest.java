package kr.shkworld.shktown.service.living;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;
import kr.shkworld.shktown.persistence.living.SlaughterStorage;
import org.bukkit.configuration.file.YamlConfiguration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 메뉴에 보이는 값이 DB의 라이센스·납품·입장 기록과 같은지 확인한다 (H2). */
class LivingStatusTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    @Test
    void readsLicenseDeliveryAndSlaughterEntries() throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var licenses = new LifeLicenseRepository();
        var deliveries = new LivingDeliveryStorage(null, licenses);
        var slaughter = new SlaughterStorage();
        LifeLicenseSchema.initialize(db);
        deliveries.initialize(db);
        slaughter.initialize(db);
        var config = new YamlConfiguration();
        config.loadFromString("""
                promotions:
                  9: { xp: 500, price: 1 }
                delivery:
                  timezone: Asia/Seoul
                  ends:
                    E: { item: 'shktown:a', amount: 1, money: 1 }
                    D: { item: 'shktown:b', amount: 1, money: 1 }
                """);
        // 문구 대신 키와 값을 그대로 돌려준다 (테스트 classpath의 평문 직렬화기는 Adventure 버전이 맞지 않는다).
        var status = new LivingStatus(deliveries,
                (key, pairs) -> pairs.length == 0 ? key : key + java.util.Arrays.toString(pairs));
        status.register(LicenseType.WOODCUTTING, LivingJobOffers.load(config));
        status.register(LicenseType.MINING, LivingJobOffers.load(new YamlConfiguration()));
        status.registerEntries(3, ZONE);
        var player = UUID.randomUUID();
        try (var c = db.getConnection()) {
            JdbcTransaction.run(c, tx -> {
                licenses.grantIfMissing(tx, player, LicenseType.WOODCUTTING, 9, 120);
                return null;
            });
            deliveries.reserveDay(c, player, LicenseType.WOODCUTTING, "e", TODAY.toEpochDay());
            deliveries.reserveDay(c, player, LicenseType.WOODCUTTING, "d", TODAY.toEpochDay() - 1);
            slaughter.enterSlot(c, player, TODAY.toEpochDay(), 3);

            var values = status.read(c, player, zone -> TODAY);

            assertEquals("living.status.owned", values.get("woodcutting_owned"));
            assertEquals("living.status.grade[grade, 9]", values.get("woodcutting_grade"));
            assertEquals("living.xp.detail[xp, 120, need, 500]", values.get("woodcutting_xp"));
            assertEquals("living.status.delivery-done", values.get("woodcutting_delivery_e"));
            assertEquals("living.status.delivery-open", values.get("woodcutting_delivery_d"));
            // D2: 메뉴 조건용 원시 값과 버튼 안내 (완료한 납품을 "클릭하면 납품합니다"로 보이지 않게)
            assertEquals("done", values.get("woodcutting_delivery_e_state"));
            assertEquals("open", values.get("woodcutting_delivery_d_state"));
            assertEquals("living.status.delivery-action-done", values.get("woodcutting_delivery_e_action"));
            assertEquals("living.status.delivery-action-open", values.get("woodcutting_delivery_d_action"));
            assertEquals("living.status.not-owned", values.get("mining_owned"));
            assertEquals("-", values.get("mining_grade"));
            assertEquals("1 / 3", values.get("skinning_entries"));
        }
    }
}
