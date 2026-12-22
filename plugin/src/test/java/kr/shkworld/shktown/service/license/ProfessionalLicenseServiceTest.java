package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.PlayerLicenseRepository;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static kr.shkworld.shktown.service.license.ProfessionalLicenseService.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class ProfessionalLicenseServiceTest {
    private final JdbcDataSource db = new JdbcDataSource();
    private final UUID player = UUID.randomUUID();

    private Connection openDatabase() throws Exception {
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var connection = db.getConnection();
        try {
            for (var name : List.of(
                    "player_licenses",
                    "professional_license_slots",
                    "professional_license_progress",
                    "active_professional_licenses"
            )) {
                String path = "/db/" + name + ".sql";
                try (var schema = Objects.requireNonNull(getClass().getResourceAsStream(path), path);
                     var statement = connection.createStatement()) {
                    statement.execute(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            return connection;
        } catch (Exception e) {
            connection.close();
            throw e;
        }
    }

    @Test
    void craftingHistorySurvivesRelinquishmentAndCookingUsesTwoSlots() throws Exception {
        try (var connection = openDatabase()) {
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(3, 9));
            var ownership = new PlayerLicenseRepository();
            assertFalse(service.hasEverAcquired(player, LicenseType.CRAFTING));
            assertThrows(IllegalStateException.class, () -> service.acquire(player, LicenseType.RECYCLING));
            assertFalse(ownership.owns(connection, player, LicenseType.RECYCLING));

            service.acquire(player, LicenseType.CRAFTING);
            assertTrue(service.hasEverAcquired(player, LicenseType.CRAFTING));
            assertTrue(ownership.owns(connection, player, LicenseType.CRAFTING));
            assertFalse(ownership.meetsLicenseRequirement(connection, player, LicenseType.CRAFTING));
            assertEquals(ACTIVATED, service.activate(player, LicenseType.CRAFTING));
            assertTrue(ownership.meetsLicenseRequirement(connection, player, LicenseType.CRAFTING));

            service.acquireProfessional(player, "test_a");
            assertEquals(ACTIVATED, service.change(player, "test_a", LicenseCategory.PROFESSIONAL, true));
            // 요리는 2칸 (12-18 기획, [임시]): 1 + 1 + 2 > 3
            service.acquire(player, LicenseType.COOKING);
            assertEquals(SLOTS_FULL, service.activate(player, LicenseType.COOKING));
            assertTrue(ownership.owns(connection, player, LicenseType.COOKING));
            assertEquals(new ProfessionalLicenseService.SlotUsage(2, 3), service.getSlotUsage(player));

            assertEquals(RELINQUISHED, service.relinquish(player, LicenseType.CRAFTING));
            assertTrue(service.hasEverAcquired(player, LicenseType.CRAFTING));
            assertFalse(ownership.owns(connection, player, LicenseType.CRAFTING));
            assertFalse(ownership.meetsLicenseRequirement(connection, player, LicenseType.CRAFTING));
            assertEquals(ACTIVATED, service.activate(player, LicenseType.COOKING));
            assertEquals(new ProfessionalLicenseService.SlotUsage(3, 3), service.getSlotUsage(player));
            // 제작을 포기해도 해금 이력이 남아 재활용(1칸, POL-097)을 살 수 있다. 칸이 가득 차 장착은 안 된다.
            service.acquire(player, LicenseType.RECYCLING);
            assertTrue(ownership.owns(connection, player, LicenseType.RECYCLING));
            assertEquals(SLOTS_FULL, service.activate(player, LicenseType.RECYCLING));
            assertEquals(RELINQUISHED, service.relinquish(player, LicenseType.COOKING));
            assertEquals(ACTIVATED, service.activate(player, LicenseType.RECYCLING));
            assertEquals(new ProfessionalLicenseService.SlotUsage(2, 3), service.getSlotUsage(player));
        }
    }

    @Test
    void fullSlotsStillAllowAcquisitionAndDeactivationFreesOneSlot() throws Exception {
        try (var connection = openDatabase()) {
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(3, 9));
            var professional = LicenseCategory.PROFESSIONAL;

            assertEquals(NOT_PROFESSIONAL, service.activate(player, LicenseType.WOODCUTTING));
            assertEquals(NOT_PROFESSIONAL, service.relinquish(player, LicenseType.WOODCUTTING),
                    "생활 라이선스는 포기할 수 없다 (POL-094)");
            assertEquals(NOT_OWNED, service.change(player, "test_a", professional, true));

            for (var id : List.of("test_a", "test_b", "test_c")) {
                service.acquireProfessional(player, id);
                assertEquals(ACTIVATED, service.change(player, id, professional, true));
            }

            service.acquireProfessional(player, "test_d");
            assertEquals(SLOTS_FULL, service.change(player, "test_d", professional, true));
            assertEquals(ALREADY_ACTIVE, service.change(player, "test_a", professional, true));

            assertEquals(RELINQUISHED, service.change(player, "test_a", professional, false));

            // 해제된 자격으로 바로 재장착하거나 중복 해제할 수 없다.
            assertEquals(NOT_OWNED, service.change(player, "test_a", professional, true));
            assertEquals(NOT_OWNED, service.change(player, "test_a", professional, false));

            // 반환된 한 칸은 이미 보유 중인 다른 자격이 사용할 수 있다.
            assertEquals(ACTIVATED, service.change(player, "test_d", professional, true));

            // A를 재취득할 수 있지만 다시 장착하려면 빈 슬롯이 필요하다.
            service.acquireProfessional(player, "test_a");
            assertEquals(SLOTS_FULL, service.change(player, "test_a", professional, true));

            assertEquals(RELINQUISHED, service.change(player, "test_d", professional, false));
            assertEquals(ACTIVATED, service.change(player, "test_a", professional, true));
        }
    }

    /** S16: 점유 칸수는 설정으로 바꿀 수 있고, 슬롯이 부족하면 장착하지 않은 채 부족한 칸수를 알려 준다. */
    @Test
    void configuredOccupancyDecidesShortage() throws Exception {
        try (var connection = openDatabase()) {
            var settings = new ProfessionalSlotSettings(3, 9, java.util.Map.of("woodworking", 3));
            var service = new ProfessionalLicenseService(db, settings);
            service.acquire(player, LicenseType.SMELTING);
            service.acquire(player, LicenseType.WOODWORKING);
            assertEquals(new ProfessionalLicenseService.Equip(ACTIVATED, 0), service.equip(player, LicenseType.SMELTING));
            assertEquals(new ProfessionalLicenseService.Equip(SLOTS_FULL, 1), service.equip(player, LicenseType.WOODWORKING));
            assertEquals(new ProfessionalLicenseService.Equip(ALREADY_ACTIVE, 0), service.equip(player, LicenseType.SMELTING));
            assertEquals(RELINQUISHED, service.relinquish(player, LicenseType.SMELTING));
            assertEquals(ACTIVATED, service.equip(player, LicenseType.WOODWORKING).result());
            assertEquals(3, service.getSlotUsage(player).used());
            assertThrows(IllegalArgumentException.class, () -> new ProfessionalSlotSettings(3, 9, java.util.Map.of("x", 4)));
        }
    }

    @Test
    void concurrentRequestsCannotTakeTheSameLastSlot() throws Exception {
        try (var connection = openDatabase()) {
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(1, 9));
            service.acquireProfessional(player, "test_a");
            service.acquireProfessional(player, "test_b");

            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);

            try (var executor = Executors.newFixedThreadPool(2)) {
                var tasks = Stream.of("test_a", "test_b")
                        .map(id -> executor.submit(() -> {
                            ready.countDown();
                            if (!start.await(5, TimeUnit.SECONDS)) {
                                throw new AssertionError("동시 실행 시작 신호 시간 초과");
                            }
                            return service.change(player, id, LicenseCategory.PROFESSIONAL, true);
                        }))
                        .toList();

                try {
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                } finally {
                    start.countDown();
                }

                var results = List.of(
                        tasks.get(0).get(10, TimeUnit.SECONDS),
                        tasks.get(1).get(10, TimeUnit.SECONDS)
                );
                assertTrue(results.contains(ACTIVATED), results.toString());
                assertTrue(results.contains(SLOTS_FULL), results.toString());
            }

            try (var statement = connection.prepareStatement("""
                    SELECT COUNT(*) FROM active_professional_licenses WHERE player_uuid = ?
                    """)) {
                statement.setString(1, player.toString());
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1));
                }
            }
        }
    }

    @Test
    void reacquiringPreservesProfessionalGradeAndExperience() throws Exception {
        try (var connection = openDatabase()) {
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(3, 9));
            var professional = LicenseCategory.PROFESSIONAL;
            String id = "test_a";

            service.acquireProfessional(player, id);
            assertProgress(connection, id, "grade_3", 0);

            // 개별 직업의 승급 기능은 이후 단계이므로 성장한 상태를 직접 준비한다.
            try (var statement = connection.prepareStatement("""
                UPDATE professional_license_progress
                SET grade_code = ?, experience = ?
                WHERE player_uuid = ? AND license_id = ?
                """)) {
                statement.setString(1, "pre_grade_2");
                statement.setInt(2, 120);
                statement.setString(3, player.toString());
                statement.setString(4, id);
                assertEquals(1, statement.executeUpdate());
            }

            assertEquals(ACTIVATED, service.change(player, id, professional, true));
            assertEquals(RELINQUISHED, service.change(player, id, professional, false));

            // 성장 기록이 남아 있어도 자격을 다시 취득하기 전에는 장착할 수 없다.
            assertProgress(connection, id, "pre_grade_2", 120);
            assertEquals(NOT_OWNED, service.change(player, id, professional, true));

            service.acquireProfessional(player, id);
            assertEquals(ACTIVATED, service.change(player, id, professional, true));
            assertProgress(connection, id, "pre_grade_2", 120);
        }
    }

    private void assertProgress(
            Connection connection, String licenseId, String expectedGrade, int expectedExperience
    ) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT grade_code, experience
            FROM professional_license_progress
            WHERE player_uuid = ? AND license_id = ?
            """)) {
            statement.setString(1, player.toString());
            statement.setString(2, licenseId);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next(), "전문 라이선스 성장 기록이 있어야 합니다.");
                assertEquals(expectedGrade, rows.getString("grade_code"));
                assertEquals(expectedExperience, rows.getInt("experience"));
            }
        }
    }

    @Test
    void slotUsageTracksEquippedLicensesAndKeepsPermanentExpansion() throws Exception {
        try (var connection = openDatabase()) {
            var service = new ProfessionalLicenseService(
                    db, new ProfessionalSlotSettings(3, 9)
            );
            var category = LicenseCategory.PROFESSIONAL;

            // 신규 플레이어는 슬롯 관리 행이 없어도 기본 3칸을 조회할 수 있다.
            var initial = service.getSlotUsage(player);
            assertEquals(0, initial.used());
            assertEquals(3, initial.capacity());
            assertEquals(3, initial.available());

            service.acquireProfessional(player, "test_a");
            assertEquals(0, service.getSlotUsage(player).used());

            assertEquals(ACTIVATED, service.change(player, "test_a", category, true));

            // 크레딧 결제는 이후 단계이므로 이미 1칸 확장한 상태만 준비한다.
            try (var statement = connection.prepareStatement("""
                UPDATE professional_license_slots
                SET extra_slots = 1
                WHERE player_uuid = ?
                """)) {
                statement.setString(1, player.toString());
                assertEquals(1, statement.executeUpdate());
            }

            var equipped = service.getSlotUsage(player);
            assertEquals(1, equipped.used());
            assertEquals(4, equipped.capacity());
            assertEquals(3, equipped.available());

            assertEquals(RELINQUISHED, service.change(player, "test_a", category, false));

            var afterRelinquish = service.getSlotUsage(player);
            assertEquals(0, afterRelinquish.used());
            assertEquals(4, afterRelinquish.capacity());
            assertEquals(4, afterRelinquish.available());
        }
    }

    @Test
    void equippedListShowsOnlyThisPlayersActiveLicensesAndProgress() throws Exception {
        try (var connection = openDatabase()) {
            var service = new ProfessionalLicenseService(
                    db, new ProfessionalSlotSettings(3, 9)
            );
            var category = LicenseCategory.PROFESSIONAL;
            var otherPlayer = UUID.randomUUID();

            assertTrue(service.getEquippedLicenses(player).isEmpty());

            service.acquireProfessional(player, "test_a");
            service.acquireProfessional(player, "test_b");
            service.acquireProfessional(otherPlayer, "test_a");

            assertEquals(ACTIVATED, service.change(player, "test_a", category, true));
            assertEquals(ACTIVATED, service.change(otherPlayer, "test_a", category, true));

            // 같은 자격을 장착한 두 사람의 성장 기록을 구분할 수 있도록 준비한다.
            try (var statement = connection.prepareStatement("""
                UPDATE professional_license_progress
                SET grade_code = ?, experience = ?
                WHERE player_uuid = ? AND license_id = ?
                """)) {
                statement.setString(1, "pre_grade_2");
                statement.setInt(2, 120);
                statement.setString(3, player.toString());
                statement.setString(4, "test_a");
                assertEquals(1, statement.executeUpdate());
            }

            assertEquals(
                    List.of(new ProfessionalLicenseService.EquippedLicense(
                            "test_a", "pre_grade_2", 120
                    )),
                    service.getEquippedLicenses(player)
            );
            assertEquals(
                    List.of(new ProfessionalLicenseService.EquippedLicense(
                            "test_a", "grade_3", 0
                    )),
                    service.getEquippedLicenses(otherPlayer)
            );

            assertEquals(RELINQUISHED, service.change(player, "test_a", category, false));
            assertTrue(service.getEquippedLicenses(player).isEmpty());
            assertEquals(1, service.getEquippedLicenses(otherPlayer).size());
        }
    }

    /**
     * LICENSE-REQ-014 (크레딧 기획서 §3.라): 4칸째 1,500 CD, 이후 칸당 2,100 CD, 최대 9칸(누적 12,000 CD).
     * CD 차감과 칸 증가는 함께 되거나 함께 안 된다. 낡은 확인(중복 요청)은 결제하지 않고, 해제해도 칸은 남는다.
     */
    @Test
    void creditSlotExpansionChargesPlannedCostsOncePerSlotAndKeepsSlots() throws Exception {
        try (var connection = openDatabase()) {
            var credits = new kr.shkworld.shktown.persistence.credit.CreditStorage();
            credits.initialize(db);
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(3, 9, java.util.Map.of(),
                    ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS));
            grant(credits, 3_600, "t:1");

            assertEquals(new ProfessionalLicenseService.ExpansionQuote(0, 3, 1_500, 3_600, false), service.quoteExpansion(player, credits));
            var first = expand(service, player, 0, credits);
            assertEquals(new ProfessionalLicenseService.SlotExpansion(ProfessionalLicenseService.Expansion.EXPANDED, 4, 1_500, 2_100), first);
            // 같은 확인을 다시 보내면(연타) 결제하지 않는다
            assertEquals(ProfessionalLicenseService.Expansion.CHANGED, expand(service, player, 0, credits).result());
            assertEquals(2_100, credits.balance(connection, player));
            assertEquals(ProfessionalLicenseService.Expansion.EXPANDED, expand(service, player, 1, credits).result());
            assertEquals(0, credits.balance(connection, player));
            // 크레딧 부족: 칸·잔액 그대로
            var poor = expand(service, player, 2, credits);
            assertEquals(new ProfessionalLicenseService.SlotExpansion(ProfessionalLicenseService.Expansion.INSUFFICIENT, 5, 2_100, 0), poor);
            assertEquals(2, service.quoteExpansion(player, credits).extraSlots());

            grant(credits, 100_000, "t:2");
            for (int extra = 2; extra < 6; extra++) {
                assertEquals(ProfessionalLicenseService.Expansion.EXPANDED, expand(service, player, extra, credits).result(), "extra " + extra);
            }
            assertEquals(ProfessionalLicenseService.Expansion.MAXED, expand(service, player, 6, credits).result());
            assertEquals(new ProfessionalLicenseService.ExpansionQuote(6, 9, -1, 103_600 - 12_000, false), service.quoteExpansion(player, credits));

            // 확장은 영구: 라이센스를 장착·해제해도 9칸
            service.acquire(player, LicenseType.SMELTING);
            assertEquals(ACTIVATED, service.equip(player, LicenseType.SMELTING).result());
            assertEquals(RELINQUISHED, service.relinquish(player, LicenseType.SMELTING));
            assertEquals(9, service.getSlotUsage(player).capacity());
            try (var statement = connection.prepareStatement(
                    "SELECT COUNT(*), SUM(delta) FROM credit_entries WHERE player_uuid = ? AND kind = 'SPEND'")) {
                statement.setString(1, player.toString());
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(6, rows.getInt(1), "칸마다 장부 1건");
                    assertEquals(-12_000, rows.getLong(2), "누적 12,000 CD");
                }
            }
        }
    }

    /**
     * 재임 중인 기관장은 슬롯 9칸이 모두 열려 있어 확장할 수 없다 ([임시] PM 결정 2026-12-20, T-PM-012).
     * 견적과 확장 모두 거부하고 CD와 추가 칸 수를 바꾸지 않으며, 기관장이 아니게 되면 전과 같이 확장된다.
     */
    @Test
    void headIsRefusedExpansionWithoutChargingAndOthersAreUnaffected() throws Exception {
        try (var connection = openDatabase()) {
            var credits = new kr.shkworld.shktown.persistence.credit.CreditStorage();
            credits.initialize(db);
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(3, 9, java.util.Map.of(),
                    ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS));
            var head = new java.util.concurrent.atomic.AtomicBoolean(true);
            service.headCheck((c, id) -> head.get());
            grant(credits, 3_600, "t:head");

            var quote = service.quoteExpansion(player, credits);
            assertTrue(quote.head());
            assertEquals(3_600, quote.balance());
            var refused = expand(service, player, 0, credits);
            assertEquals(new ProfessionalLicenseService.SlotExpansion(ProfessionalLicenseService.Expansion.HEAD, 9, 1_500, 3_600), refused);
            assertEquals(3_600, credits.balance(connection, player), "CD 차감 없음");
            assertEquals(0, storedExtraSlots(connection), "추가 칸 수 그대로");

            // 견적은 기관장이 아닐 때 받았지만 확정 전에 기관장이 된 경우도 막는다
            head.set(false);
            assertFalse(service.quoteExpansion(player, credits).head());
            head.set(true);
            assertEquals(ProfessionalLicenseService.Expansion.HEAD, expand(service, player, 0, credits).result());
            assertEquals(3_600, credits.balance(connection, player));
            assertEquals(0, storedExtraSlots(connection));

            // 기관장이 아니면 전과 같다
            head.set(false);
            assertEquals(new ProfessionalLicenseService.ExpansionQuote(0, 3, 1_500, 3_600, false), service.quoteExpansion(player, credits));
            assertEquals(new ProfessionalLicenseService.SlotExpansion(ProfessionalLicenseService.Expansion.EXPANDED, 4, 1_500, 2_100),
                    expand(service, player, 0, credits));
            assertEquals(1, storedExtraSlots(connection));
        }
    }

    private int storedExtraSlots(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT extra_slots FROM professional_license_slots WHERE player_uuid = ?")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    /** 같은 확인을 동시에 두 번 보내도 한 칸만 늘고 한 번만 차감된다. */
    @Test
    void concurrentExpansionChargesOnlyOnce() throws Exception {
        try (var connection = openDatabase()) {
            var credits = new kr.shkworld.shktown.persistence.credit.CreditStorage();
            credits.initialize(db);
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(3, 9, java.util.Map.of(),
                    ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS));
            grant(credits, 10_000, "t:1");
            var pool = Executors.newFixedThreadPool(2);
            try {
                var start = new CountDownLatch(1);
                var a = pool.submit(() -> { start.await(); return expand(service, player, 0, credits).result(); });
                var b = pool.submit(() -> { start.await(); return expand(service, player, 0, credits).result(); });
                start.countDown();
                var results = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
                assertEquals(1, results.stream().filter(r -> r == ProfessionalLicenseService.Expansion.EXPANDED).count(), results.toString());
            } finally {
                pool.shutdownNow();
            }
            assertEquals(8_500, credits.balance(connection, player));
            assertEquals(4, service.getSlotUsage(player).capacity());
        }
    }

    @Test
    void expansionCostSettingsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new ProfessionalSlotSettings(3, 9, java.util.Map.of(), List.of(1_500L)),
                "칸 수와 비용 개수가 다르면 거부");
        assertThrows(IllegalArgumentException.class, () -> new ProfessionalSlotSettings(3, 5, java.util.Map.of(), List.of(0L, 10L)),
                "0 CD(무료 확장)는 거부");
        assertThrows(IllegalArgumentException.class, () -> new ProfessionalSlotSettings(3, 5, java.util.Map.of(), List.of(-1L, 10L)));
        var disabled = new ProfessionalSlotSettings(3, 9);
        assertEquals(-1, disabled.nextExpansionCost(0), "비용 미설정이면 확장 불가");
        var planned = new ProfessionalSlotSettings(3, 9, java.util.Map.of(), ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS);
        assertEquals(1_500, planned.nextExpansionCost(0));
        assertEquals(2_100, planned.nextExpansionCost(5));
        assertEquals(-1, planned.nextExpansionCost(6));
        assertEquals(12_000, ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS.stream().mapToLong(Long::longValue).sum());
    }

    /** L4 D7: 칸이 실제로 바뀐 커밋(장착·해제·확장)만 알린다. 수첩 칸 캐시는 이 알림으로 비워진다. */
    @Test
    void slotsChangedIsReportedOnlyForCommittedSlotChanges() throws Exception {
        try (var connection = openDatabase()) {
            var credits = new kr.shkworld.shktown.persistence.credit.CreditStorage();
            credits.initialize(db);
            var service = new ProfessionalLicenseService(db, new ProfessionalSlotSettings(3, 9, java.util.Map.of(),
                    ProfessionalSlotSettings.PLANNED_EXPANSION_CREDITS));
            var changed = new java.util.ArrayList<UUID>();
            service.onSlotsChanged(changed::add);
            service.acquire(player, LicenseType.CRAFTING);
            service.acquire(player, LicenseType.COOKING);
            service.acquire(player, LicenseType.SMELTING);
            assertTrue(changed.isEmpty(), "취득은 칸을 바꾸지 않는다");

            assertEquals(ACTIVATED, service.equip(player, LicenseType.CRAFTING).result());
            assertEquals(List.of(player), changed);
            assertEquals(ALREADY_ACTIVE, service.equip(player, LicenseType.CRAFTING).result());
            assertEquals(ACTIVATED, service.equip(player, LicenseType.COOKING).result());
            assertEquals(SLOTS_FULL, service.equip(player, LicenseType.SMELTING).result());
            assertEquals(List.of(player, player), changed, "그대로이거나 칸 부족이면 알리지 않는다");

            assertEquals(RELINQUISHED, service.relinquish(player, LicenseType.COOKING));
            assertEquals(NOT_OWNED, service.relinquish(player, LicenseType.COOKING), "해제는 보유도 내려놓는다");
            assertEquals(3, changed.size());

            assertEquals(ProfessionalLicenseService.Expansion.INSUFFICIENT, expand(service, player, 0, credits).result());
            grant(credits, 1_500, "t:1");
            assertEquals(ProfessionalLicenseService.Expansion.CHANGED, expand(service, player, 1, credits).result());
            assertEquals(3, changed.size(), "확장하지 못하면 알리지 않는다");
            assertEquals(ProfessionalLicenseService.Expansion.EXPANDED, expand(service, player, 0, credits).result());
            assertEquals(4, changed.size());

            // 알림이 실패해도 커밋된 해제는 성공으로 돌려준다 (호출자가 실패로 안내하지 않게)
            service.onSlotsChanged(id -> { throw new IllegalStateException("비활성화 중"); });
            assertEquals(RELINQUISHED, service.relinquish(player, LicenseType.CRAFTING));
            assertTrue(service.getEquippedLicenses(player).isEmpty());
        }
    }

    private void grant(kr.shkworld.shktown.persistence.credit.CreditStorage credits, long amount, String ref) throws Exception {
        kr.shkworld.shktown.persistence.JdbcTransaction.run(db, c -> credits.grant(c, player, amount,
                kr.shkworld.shktown.core.credit.CreditTypes.Kind.GRANT, ref, "test", null, 1));
    }

    /** 안내받은 비용 그대로 확정한다. */
    private static ProfessionalLicenseService.SlotExpansion expand(ProfessionalLicenseService service, UUID player, int extra,
            kr.shkworld.shktown.persistence.credit.CreditStorage credits) throws Exception {
        return service.expand(player, extra, service.settings().nextExpansionCost(extra), credits);
    }
}
