package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 개발 서버 계정 초기화(/shkdev preset reset)의 DB 약속: 대상의 라이센스 기록만 외래 키 순서대로 모두 지운다. */
abstract class PlayerLicenseResetContract {
    abstract DataSource newDatabase() throws Exception;

    private final PlayerLicenseRepository licenses = new PlayerLicenseRepository();
    private final LifeLicenseRepository life = new LifeLicenseRepository();
    private final ProfessionalProgressRepository professional = new ProfessionalProgressRepository();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        LifeLicenseSchema.initialize(db);
        ProfessionalLicenseSchema.initialize(db);
    }

    private void seed(UUID player) throws Exception {
        JdbcTransaction.run(db, c -> {
            life.grantIfMissing(c, player, LicenseType.FISHING, 5, 3);
            life.grantIfMissing(c, player, LicenseType.MINING, 9, 0);
            professional.grant(c, player, LicenseType.WOODWORKING);
            professional.grant(c, player, LicenseType.COOKING);
            try (var s = c.prepareStatement("INSERT INTO active_professional_licenses VALUES (?, 'woodworking')")) {
                s.setString(1, player.toString());
                s.executeUpdate();
            }
            return null;
        });
    }

    private int count(String table, UUID player) throws Exception {
        try (var c = db.getConnection(); var s = c.prepareStatement("SELECT COUNT(*) FROM " + table + " WHERE player_uuid = ?")) {
            s.setString(1, player.toString());
            try (var rows = s.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    @Test
    void removesEveryLicenseRecordOfTheTargetAndCountsThem() throws Exception {
        var target = UUID.randomUUID();
        seed(target);
        var removed = JdbcTransaction.run(db, c -> licenses.deleteAll(c, target));
        assertEquals(new PlayerLicenseRepository.Removed(2, 2, 1, 4), removed);
        assertFalse(removed.none());
        for (var table : new String[]{"active_professional_licenses", "life_license_progress",
                "professional_license_progress", "player_licenses"}) {
            assertEquals(0, count(table, target), table);
        }
    }

    @Test
    void leavesOtherPlayersUntouchedAndIsRepeatable() throws Exception {
        var target = UUID.randomUUID();
        var other = UUID.randomUUID();
        seed(target);
        seed(other);
        JdbcTransaction.run(db, c -> licenses.deleteAll(c, target));
        assertEquals(4, count("player_licenses", other));
        assertEquals(2, count("life_license_progress", other));
        assertEquals(1, count("active_professional_licenses", other));
        assertTrue(JdbcTransaction.run(db, c -> licenses.deleteAll(c, target)).none(), "두 번째는 지울 것이 없다");
    }

    @Test
    void aFailedTransactionRestoresEverything() throws Exception {
        // 목적: 기록 저장(감사)이 실패하면 지운 것도 되돌아가야 한다 (한 트랜잭션).
        var target = UUID.randomUUID();
        seed(target);
        try {
            JdbcTransaction.run(db, c -> {
                licenses.deleteAll(c, target);
                throw new IllegalStateException("감사 기록 실패");
            });
        } catch (IllegalStateException expected) {
            // 롤백 확인은 아래에서
        }
        assertEquals(4, count("player_licenses", target));
        assertEquals(2, count("life_license_progress", target));
    }
}
