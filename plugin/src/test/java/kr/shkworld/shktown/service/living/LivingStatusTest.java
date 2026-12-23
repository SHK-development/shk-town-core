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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 메뉴에 보이는 값이 DB의 라이센스·납품·입장 기록과 같은지 확인한다 (H2). */
class LivingStatusTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    /** 오늘 정오 (한국 시간). */
    private static final java.time.Instant NOW = TODAY.atTime(12, 0).atZone(ZONE).toInstant();
    /** 기본 리셋 주기(24시간)에서 오늘의 일일 납품 기간 번호 = 오늘 0시(한국 시간)의 epoch 초. */
    private static final long PERIOD = TODAY.atStartOfDay(ZONE).toEpochSecond();

    /** 전문 직업도 생활 직업과 같은 키를 채운다 (라이센스 수첩, LICENSE-REQ-032). */
    @Test
    void professionsFillTheSameKeysWithProfessionalGradeNames() throws Exception {
        var status = new LivingStatus(null, (key, pairs) -> pairs.length == 0 ? key : key + java.util.Arrays.toString(pairs));
        var owner = UUID.randomUUID();
        status.registerProfession(LicenseType.WOODWORKING, java.util.Map.of(
                        5, new LivingStatus.Rule(1000, 800_000, java.util.Map.of()),
                        4, new LivingStatus.Rule(3500, 1_200_000, java.util.Map.of())),
                new LivingStatus.Offer(500_000, java.util.Map.of("shktown:log_e", 16)), LivingStatus.HistoryReader.NOT_NEEDED,
                (connection, player) -> player.equals(owner) ? java.util.Optional.of(new LivingStatus.Progress(4, 700))
                        : java.util.Optional.empty());
        status.registerProfession(LicenseType.SMELTING, java.util.Map.of(), null, (connection, player) -> player.equals(owner),
                (connection, player) -> java.util.Optional.of(new LivingStatus.Progress(1, 99)));

        var values = status.read(null, owner, NOW);

        assertEquals("living.status.owned", values.get("woodworking_owned"));
        assertEquals("준2급", values.get("woodworking_grade"));
        assertEquals("4", values.get("woodworking_grade_raw"));
        assertEquals("700", values.get("woodworking_xp_raw"));
        assertEquals("3500", values.get("woodworking_xp_next_raw"));
        assertEquals("living.xp.detail[xp, 700, need, 3,500]", values.get("woodworking_xp"), "표시용 값은 천 단위 쉼표 (L4-19)");
        assertEquals("1급", values.get("smelting_grade"));
        assertEquals("", values.get("smelting_xp_next_raw"), "최고 등급이면 다음 승급 경험치가 비어 있다");
        assertEquals("living.xp.max", values.get("smelting_xp"));
        assertEquals("yes", values.get("woodworking_license_history"));
        assertEquals("yes", values.get("smelting_license_history"));

        var stranger = status.read(null, UUID.randomUUID(), NOW);
        assertEquals("living.status.not-owned", stranger.get("woodworking_owned"), "내려놓았거나 없는 전문 라이센스");
        assertEquals("-", stranger.get("woodworking_grade"));
        assertEquals("no", stranger.get("smelting_license_history"));
    }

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
        status.registerEntries(3, 3, ZONE);
        var player = UUID.randomUUID();
        try (var c = db.getConnection()) {
            JdbcTransaction.run(c, tx -> {
                licenses.grantIfMissing(tx, player, LicenseType.WOODCUTTING, 9, 120);
                return null;
            });
            deliveries.reserveDay(c, player, LicenseType.WOODCUTTING, "e", PERIOD);
            deliveries.reserveDay(c, player, LicenseType.WOODCUTTING, "d", PERIOD - 86_400);
            slaughter.enterSlot(c, player, PERIOD, 3);

            var values = status.read(c, player, NOW);

            assertEquals("living.status.owned", values.get("woodcutting_owned"));
            assertEquals("living.status.grade[grade, 9]", values.get("woodcutting_grade"));
            assertEquals("living.xp.detail[xp, 120, need, 500]", values.get("woodcutting_xp"));
            assertEquals("9", values.get("woodcutting_grade_raw"));
            assertEquals("500", values.get("woodcutting_xp_next_raw"), "수첩: 다음 승급 경험치 (LICENSE-REQ-032)");
            assertEquals("living.status.delivery-done", values.get("woodcutting_delivery_e"));
            assertEquals("living.status.delivery-open", values.get("woodcutting_delivery_d"));
            // D2: 메뉴 조건용 원시 값과 버튼 안내 (완료한 납품을 "클릭하면 납품합니다"로 보이지 않게)
            assertEquals("done", values.get("woodcutting_delivery_e_state"));
            assertEquals("open", values.get("woodcutting_delivery_d_state"));
            assertEquals("living.status.delivery-action-done[reset, 00:00]", values.get("woodcutting_delivery_e_action"),
                    "완료 안내는 다음 리셋 시각을 읽는다 (24h 기본이면 00:00)");
            assertEquals("00:00", values.get("woodcutting_delivery_e_reset"));
            assertEquals("living.status.delivery-action-open", values.get("woodcutting_delivery_d_action"));
            assertEquals("living.status.not-owned", values.get("mining_owned"));
            assertEquals("-", values.get("mining_grade"));
            assertEquals("1 / 3", values.get("skinning_entries"));
            assertEquals("00:00", values.get("skinning_reset"));
            assertEquals("하루", values.get("skinning_period"));
            // D5: 라이센스 구매 버튼과 기본 입장권 구매 한도
            assertEquals("owned", values.get("woodcutting_license_state"));
            assertEquals("living.status.license-action-owned", values.get("woodcutting_license_action"));
            assertEquals("open", values.get("mining_license_state"));
            assertEquals("0 / 3", values.get("skinning_basic_bought"));
            assertEquals("open", values.get("skinning_basic_state"));
            assertEquals("living.status.buy-action-open", values.get("skinning_basic_action"));

            assertTrue(slaughter.grantTickets(c, player, 3, true, PERIOD, 3));
            values = status.read(c, player, NOW);
            assertEquals("3 / 3", values.get("skinning_basic_bought"));
            assertEquals("limit", values.get("skinning_basic_state"), "한도에 닿으면 구매 버튼이 눌리지 않는다");
            assertEquals("living.status.ticket-action-limit[limit, 3, period, 하루, reset, 00:00]", values.get("skinning_basic_action"));
            assertEquals("open", status.read(c, player, NOW.plus(java.time.Duration.ofDays(1))).get("skinning_basic_state"),
                    "다음 날 다시 구매 가능");
        }
    }
}
