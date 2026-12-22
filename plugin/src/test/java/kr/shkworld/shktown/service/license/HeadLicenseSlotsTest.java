package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.persistence.civil.CivilStorage.Member;
import kr.shkworld.shktown.service.civil.CivilHeads;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static kr.shkworld.shktown.service.license.ProfessionalLicenseService.Result.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 기관장의 전문 슬롯 점유 (POLICIES-POL-106). 점유는 저장하지 않고 소속에서 파생한다: 기관장이면 칸 전부(확장 무관)를 쓰고
 * 장착할 수 없으며, 기관장이 아니게 되면 저장된 값 그대로 즉시 돌아온다.
 */
class HeadLicenseSlotsTest {
    private static final String LICENSE = "test_a";
    private static final ProfessionalSlotSettings SETTINGS = new ProfessionalSlotSettings(3, 9);

    private final JdbcDataSource db = new JdbcDataSource();
    private final UUID player = UUID.randomUUID();
    private final AtomicBoolean head = new AtomicBoolean();
    private ProfessionalLicenseService service;

    @BeforeEach
    void setUp() throws Exception {
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (var connection = db.getConnection()) {
            for (var name : List.of("player_licenses", "professional_license_slots", "professional_license_progress",
                    "active_professional_licenses")) {
                String path = "/db/" + name + ".sql";
                try (var schema = Objects.requireNonNull(getClass().getResourceAsStream(path), path);
                     var statement = connection.createStatement()) {
                    statement.execute(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        service = new ProfessionalLicenseService(db, SETTINGS);
        service.headCheck((connection, id) -> head.get());
    }

    private void setExtraSlots(int extra) throws Exception {
        try (var connection = db.getConnection();
             var statement = connection.prepareStatement(
                     "UPDATE professional_license_slots SET extra_slots = ? WHERE player_uuid = ?")) {
            statement.setInt(1, extra);
            statement.setString(2, player.toString());
            assertEquals(1, statement.executeUpdate());
        }
    }

    @Test
    void headOccupiesEverySlotAndCannotEquipButKeepsOwnedLicense() throws Exception {
        // 목적: 기관장이면 장착이 막히고(점유), 막힌 라이센스는 보유 기록이 그대로 남는다(유실 없음).
        service.acquireProfessional(player, LICENSE);
        head.set(true);

        assertEquals(HEAD_RESERVED, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, true));
        assertEquals(new ProfessionalLicenseService.SlotUsage(9, 9, true), service.getSlotUsage(player));
        assertEquals(0, service.getSlotUsage(player).available());
        assertTrue(service.getEquippedLicenses(player).isEmpty());
        try (var connection = db.getConnection(); var st = connection.createStatement();
             var rows = st.executeQuery("SELECT COUNT(*) FROM player_licenses WHERE license_id = '" + LICENSE + "'")) {
            rows.next();
            assertEquals(1, rows.getInt(1), "막혀도 보유 기록은 남는다");
        }
    }

    @Test
    void occupancyIsMaximumRegardlessOfExpansion() throws Exception {
        // 목적: 확장 칸 수와 관계없이 점유 = 최대(설정값). 하드코딩이 아니라 maximum을 따른다.
        service.acquireProfessional(player, LICENSE);
        setExtraSlots(4);
        head.set(true);
        assertEquals(new ProfessionalLicenseService.SlotUsage(9, 9, true), service.getSlotUsage(player));

        var small = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(2, 5));
        small.headCheck((connection, id) -> true);
        assertEquals(new ProfessionalLicenseService.SlotUsage(5, 5, true), small.getSlotUsage(player));
    }

    @Test
    void occupancyReleasesWhenNoLongerHeadWithoutAnyStoredState() throws Exception {
        // 목적: 해임·직급 변경은 별도 해제 처리 없이 즉시 원래 칸 수로 돌아간다 (파생 방식).
        service.acquireProfessional(player, LICENSE);
        setExtraSlots(1);
        head.set(true);
        assertEquals(HEAD_RESERVED, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, true));

        head.set(false);
        assertEquals(new ProfessionalLicenseService.SlotUsage(0, 4, false), service.getSlotUsage(player));
        assertEquals(ACTIVATED, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, true));
        assertEquals(new ProfessionalLicenseService.SlotUsage(1, 4), service.getSlotUsage(player));
    }

    @Test
    void headWithLegacyEquippedLicenseKeepsItButCannotEquipMoreAndMayRelinquish() throws Exception {
        // 목적: 기관장이 되기 전에 장착한 라이센스는 사라지지 않고, 새로 장착은 못 하며, 스스로 해제는 할 수 있다.
        service.acquireProfessional(player, LICENSE);
        assertEquals(ACTIVATED, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, true));
        head.set(true);

        assertEquals(ALREADY_ACTIVE, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, true));
        assertEquals(1, service.getEquippedLicenses(player).size());
        assertEquals(RELINQUISHED, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, false));
    }

    @Test
    void headBoardShowsEveryUnusedSlotAsReserved() throws Exception {
        service.acquireProfessional(player, LICENSE);
        head.set(true);
        var board = service.slotBoard(player);

        assertEquals("9", board.value("used"));
        assertEquals("9", board.value("open"));
        assertEquals("", board.value("next_cost"), "기관장 칸은 확장 대상이 아니다");
        for (int i = 1; i <= 9; i++) {
            assertEquals("reserved", board.value("slot_" + i));
        }
        head.set(false);
        assertEquals("empty", service.slotBoard(player).value("slot_1"));
    }

    @Test
    void appointmentCheckListsEquippedLicensesSoTheCallerCanRefuseWithoutLosingThem() throws Exception {
        // 목적: 장착 중이면 목록이 비어 있지 않아 임명을 거부할 수 있고(자격증 소멸 없음), 장착 후 해제하면 비어 임명할 수 있다.
        service.acquireProfessional(player, LICENSE);
        assertEquals(ACTIVATED, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, true));
        assertEquals(List.of(LICENSE), JdbcTransaction.run(db, c -> service.equippedForAppointment(c, player)));
        assertEquals(1, service.getEquippedLicenses(player).size(), "확인만 하고 해제하지 않는다");

        assertEquals(RELINQUISHED, service.change(player, LICENSE, LicenseCategory.PROFESSIONAL, false));
        assertEquals(List.of(), JdbcTransaction.run(db, c -> service.equippedForAppointment(c, player)));
    }

    @Test
    void civilHeadCheckReadsRankFromMembership() throws Exception {
        // 목적: 기관장급 직급만 기관장으로 본다. 소속 없음·일반 직급·설정에 없는 직급은 아니다.
        var storage = new CivilStorage();
        storage.initialize(db);
        var rules = new CivilRules(java.util.Map.of("police", new CivilRules.Agency("police", "경찰청",
                List.of(new CivilRules.Rank("chief", "경찰청장", 0, 100, 0), new CivilRules.Rank("officer", "순경", 7, 100, 0)),
                Optional.empty())), Duration.ofMinutes(5), java.time.ZoneId.of("Asia/Seoul"));
        var check = CivilHeads.check(() -> rules, storage);

        try (var connection = db.getConnection()) {
            assertFalse(check.isHead(connection, player), "소속 없음");
        }
        JdbcTransaction.run(db, c -> {
            storage.put(c, new Member(player, "A", "police", "officer"), "t", 1);
            return null;
        });
        try (var connection = db.getConnection()) {
            assertFalse(check.isHead(connection, player), "일반 직급");
        }
        JdbcTransaction.run(db, c -> {
            storage.put(c, new Member(player, "A", "police", "chief"), "t", 2);
            return null;
        });
        try (var connection = db.getConnection()) {
            assertTrue(check.isHead(connection, player), "기관장");
        }
        JdbcTransaction.run(db, c -> {
            storage.put(c, new Member(player, "A", "police", "gone"), "t", 3);
            return null;
        });
        try (var connection = db.getConnection()) {
            assertFalse(check.isHead(connection, player), "설정에 없는 직급");
        }
        JdbcTransaction.run(db, c -> storage.remove(c, player));
        try (var connection = db.getConnection()) {
            assertFalse(check.isHead(connection, player), "해임");
        }
    }
}
