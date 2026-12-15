package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.TutorialLicenseGrantSettings;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.PlayerLicenseRepository;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TutorialLicenseGrantServiceTest {
    private record Progress(int grade, int experience) {}

    @Test
    void miningExperienceRequiresTheLicenseAndPreservesGradeAndOtherProgress() throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var playerId = UUID.randomUUID();
        var repository = new LifeLicenseRepository();
        try (var connection = db.getConnection()) {
            LifeLicenseSchema.initialize(db);
            assertFalse(repository.addExperience(connection, playerId, LicenseType.MINING, 2));

            connection.setAutoCommit(false);
            repository.grantIfMissing(connection, playerId, LicenseType.MINING, 8, 10);
            repository.grantIfMissing(connection, playerId, LicenseType.WOODCUTTING, 9, 4);
            connection.commit();
            connection.setAutoCommit(true);

            assertTrue(repository.addExperience(connection, playerId, LicenseType.MINING, 2));
            assertTrue(repository.addExperience(connection, playerId, LicenseType.MINING, 2));
            assertEquals(new LifeLicenseRepository.Progress(8, 14),
                    repository.findProgress(connection, playerId, LicenseType.MINING).orElseThrow());
            assertEquals(new LifeLicenseRepository.Progress(9, 4),
                    repository.findProgress(connection, playerId, LicenseType.WOODCUTTING).orElseThrow());
        }
    }

    @Test
    void grantMissingLicensesAndPreservesExistingProgress() throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");

        try (var connection = db.getConnection()) {
            LifeLicenseSchema.initialize(db);

            var settings = TutorialLicenseGrantSettings.from(Map.of(
                    "types", List.of("woodcutting", "mining", "fishing"),
                    "initial-grade", 9,
                    "initial-experience", 0
            ));
            var licenses = new PlayerLicenseRepository();
            var lifeLicenses = new LifeLicenseRepository();
            var service = new TutorialLicenseGrantService(db, lifeLicenses, settings);
            var playerId =  UUID.randomUUID();
            var beginner = new Progress(9, 0);

            assertTrue(lifeLicenses.findProgress(connection, playerId, LicenseType.WOODCUTTING).isEmpty());

            assertFalse(licenses.meetsLicenseRequirement(
                    connection, playerId, LicenseType.WOODCUTTING
            ));

            // 반환값 = 이번에 새로 지급한 자격 (안내 문구가 이 목록만 보여 준다)
            assertEquals(List.of(LicenseType.WOODCUTTING, LicenseType.MINING, LicenseType.FISHING),
                    service.grantInitialLicense(playerId));
            LifeLicenseSchema.initialize(db);

            assertTrue(licenses.meetsLicenseRequirement(
                    connection, playerId, LicenseType.WOODCUTTING
            ));
            assertFalse(licenses.meetsLicenseRequirement(
                    connection, playerId, LicenseType.FARMING
            ));

            assertEquals(Map.of(
                    "woodcutting", beginner,
                    "mining", beginner,
                    "fishing", beginner
            ), readLicenses(connection, playerId));
            assertTrue(licenses.owns(connection, playerId, LicenseType.FISHING));

            try (var advance = connection.prepareStatement("""
                    UPDATE life_license_progress SET grade = 8, experience = 120
                    WHERE player_uuid = ? AND license_id = 'woodcutting'
                    """);
                 var remove = connection.prepareStatement("""
                    DELETE FROM life_license_progress
                    WHERE player_uuid = ? AND license_id = 'fishing'
                    """)) {
                advance.setString(1, playerId.toString());
                remove.setString(1, playerId.toString());
                assertEquals(1, advance.executeUpdate());
                assertEquals(1, remove.executeUpdate());
            }

            assertThrows(SQLException.class, () -> lifeLicenses.findProgress(connection, playerId, LicenseType.FISHING));

            // 다시 완료: 보유 행이 있으면 진행 행만 복구하고 새 지급으로 세지 않는다
            assertEquals(List.of(), service.grantInitialLicense(playerId));
            assertEquals(List.of(), service.grantInitialLicense(playerId));

            assertEquals(Map.of(
                    "woodcutting", new Progress(8, 120),
                    "mining", beginner,
                    "fishing", beginner
            ), readLicenses(connection, playerId));
            assertEquals(
                    new LifeLicenseRepository.Progress(8, 120),
                    lifeLicenses.findProgress(connection, playerId, LicenseType.WOODCUTTING).orElseThrow()
            );

            var customSettings = TutorialLicenseGrantSettings.from(Map.of(
                    "types", List.of("mining"),
                    "initial-grade", 8,
                    "initial-experience", 25
            ));
            var customService = new TutorialLicenseGrantService(db, lifeLicenses, customSettings);

            var anotherPlayer = UUID.randomUUID();
            assertEquals(List.of(LicenseType.MINING), customService.grantInitialLicense(anotherPlayer));

            assertEquals(Map.of(
                    "mining", new Progress(8, 25)
            ), readLicenses(connection, anotherPlayer));

            // 일부만 이미 가진 경우: 없는 것만 새로 지급으로 세고, 가진 자격의 진행은 그대로 둔다
            assertEquals(List.of(LicenseType.WOODCUTTING, LicenseType.FISHING), service.grantInitialLicense(anotherPlayer));
            assertEquals(new Progress(8, 25), readLicenses(connection, anotherPlayer).get("mining"));

            try (var statement = connection.createStatement()) {
                statement.execute("""
                        ALTER TABLE life_license_progress
                        ADD CONSTRAINT reject_teset_player_fishing
                        CHECK (license_id <> 'fishing' OR player_uuid <> '00000000-0000-0000-0000-000000000001')
                        """);
            }

            var failedPlayer = UUID.fromString("00000000-0000-0000-0000-000000000001");
            assertThrows(SQLException.class, () -> service.grantInitialLicense(failedPlayer));
            assertFalse(licenses.owns(connection, failedPlayer, LicenseType.WOODCUTTING));
            assertTrue(readLicenses(connection, failedPlayer).isEmpty());

            var farmer = UUID.randomUUID();

            // 자동 커밋 상태에서 호출해도 보유 행만 남는 일이 없어야 한다.
            assertThrows(IllegalStateException.class, () -> lifeLicenses.grantIfMissing(
                    connection, farmer, LicenseType.FARMING, 9, 0
            ));
            assertFalse(licenses.owns(connection, farmer, LicenseType.FARMING));

            try (var transaction = db.getConnection()) {
                transaction.setAutoCommit(false);
                try {
                    lifeLicenses.grantIfMissing(transaction, farmer, LicenseType.FARMING, 9, 0);
                    transaction.commit();
                } catch (SQLException | RuntimeException failure) {
                    transaction.rollback();
                    throw failure;
                }
            }

            assertEquals(
                    new LifeLicenseRepository.Progress(9, 0),
                    lifeLicenses.findProgress(connection, farmer, LicenseType.FARMING).orElseThrow()
            );
            assertFalse(licenses.owns(connection, farmer, LicenseType.WOODCUTTING));

            var graduatingPlayer = UUID.randomUUID();

            try (var transaction = db.getConnection()) {
                transaction.setAutoCommit(false);

                service.grantInitialLicense(transaction, graduatingPlayer);
                assertTrue(licenses.owns(transaction, graduatingPlayer, LicenseType.WOODCUTTING));

                transaction.rollback();
            }

            assertFalse(licenses.owns(connection, graduatingPlayer, LicenseType.WOODCUTTING));
            assertFalse(licenses.owns(connection, graduatingPlayer, LicenseType.FISHING));
            assertFalse(licenses.owns(connection, graduatingPlayer, LicenseType.MINING));
        }
    }

    @Test
    void concurrentGraduationGrantsEachInitialLicenseOnce() throws Exception {
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var playerId = UUID.randomUUID();
        var settings = new TutorialLicenseGrantSettings(
                List.of(LicenseType.WOODCUTTING, LicenseType.MINING, LicenseType.FISHING), 9, 0
        );
        var service = new TutorialLicenseGrantService(db, new LifeLicenseRepository(), settings);

        try (var connection = db.getConnection(); var executor = Executors.newFixedThreadPool(2)) {
            LifeLicenseSchema.initialize(db);
            var start = new CyclicBarrier(2);
            var first = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                service.grantInitialLicense(playerId);
                return null;
            });
            var second = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                service.grantInitialLicense(playerId);
                return null;
            });
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);

            var beginner = new Progress(9, 0);
            assertEquals(Map.of("woodcutting", beginner, "mining", beginner, "fishing", beginner),
                    readLicenses(connection, playerId));
            var ownership = new PlayerLicenseRepository();
            for (var type : settings.types()) {
                assertTrue(ownership.owns(connection, playerId, type));
            }
        }
    }

    private Map<String, Progress> readLicenses(Connection connection, UUID playerId) throws SQLException {
        var result = new HashMap<String, Progress>();
        try (var statement = connection.prepareStatement("""
                SELECT license_id, grade, experience
                FROM life_license_progress WHERE player_uuid = ?
                """)) {
            statement.setString(1, playerId.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.put(rows.getString("license_id"), new Progress(rows.getInt("grade"), rows.getInt("experience")));
                }
            }
        }
        return result;
    }
}
