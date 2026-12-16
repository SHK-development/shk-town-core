package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.persistence.SqlSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 폐지 라이센스 정리: 해당 ID 행만 보관 후 삭제, 다른 라이센스는 그대로, 두 번째 실행은 아무것도 하지 않는다. H2·MySQL 공통.
 * 납품 표·전문 표가 있는 DB와 없는 DB를 모두 다룬다 (exists 분기).
 */
abstract class RetiredLicensesContract {
    abstract DataSource newDatabase() throws Exception;

    private DataSource db;
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        db = newDatabase();
        LifeLicenseSchema.initialize(db);
    }

    private void sql(String statement, Object... args) throws SQLException {
        try (var connection = db.getConnection(); var prepared = connection.prepareStatement(statement)) {
            for (int i = 0; i < args.length; i++) {
                prepared.setObject(i + 1, args[i]);
            }
            prepared.executeUpdate();
        }
    }

    private long count(String statement, Object... args) throws SQLException {
        try (var connection = db.getConnection(); var prepared = connection.prepareStatement(statement)) {
            for (int i = 0; i < args.length; i++) {
                prepared.setObject(i + 1, args[i]);
            }
            try (var rows = prepared.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private void license(UUID player, String id, int grade, int xp) throws SQLException {
        sql("INSERT INTO player_licenses (player_uuid, license_id) VALUES (?, ?)", player.toString(), id);
        sql("INSERT INTO life_license_progress (player_uuid, license_id, grade, experience) VALUES (?, ?, ?, ?)",
                player.toString(), id, grade, xp);
    }

    @Test
    void movesOnlyTheRetiredLicenseAndKeepsItsValues() throws Exception {
        SqlSchema.run(db, List.of("/db/life_deliveries.sql"));
        license(a, "gathering", 7, 1234);
        license(a, "fishing", 9, 10);
        license(b, "gathering", 9, 0);
        sql("INSERT INTO life_deliveries (player_uuid, license_id, tier, day_number) VALUES (?, 'gathering', 'E', 20000)", a.toString());
        sql("INSERT INTO life_deliveries (player_uuid, license_id, tier, day_number) VALUES (?, 'fishing', 'E', 20000)", a.toString());

        int moved = RetiredLicenses.retire(db, "gathering", "시험", 99L);

        assertEquals(5, moved, "면허 2 + 진행 2 + 납품 1");
        assertEquals(0, count("SELECT COUNT(*) FROM player_licenses WHERE license_id = 'gathering'"));
        assertEquals(0, count("SELECT COUNT(*) FROM life_license_progress WHERE license_id = 'gathering'"));
        assertEquals(0, count("SELECT COUNT(*) FROM life_deliveries WHERE license_id = 'gathering'"));
        assertEquals(1, count("SELECT COUNT(*) FROM life_license_progress WHERE license_id = 'fishing' AND experience = 10"));
        assertEquals(1, count("SELECT COUNT(*) FROM life_deliveries WHERE license_id = 'fishing'"));
        assertEquals(1, count("""
                SELECT COUNT(*) FROM retired_license_rows WHERE source_table = 'life_license_progress' AND player_uuid = ?
                AND grade = 7 AND experience = 1234 AND reason = '시험' AND retired_at = 99
                """, a.toString()), "등급·경험치를 그대로 보관한다");
        assertEquals(1, count("SELECT COUNT(*) FROM retired_license_rows WHERE source_table = 'life_deliveries' AND tier = 'E' AND day_number = 20000"));

        assertEquals(0, RetiredLicenses.retire(db, "gathering", "시험", 100L), "남은 행이 없으면 아무것도 하지 않는다");
        assertEquals(5, count("SELECT COUNT(*) FROM retired_license_rows"));
    }

    @Test
    void strayProfessionalRowsDoNotBlockTheDelete() throws Exception {
        // 생활 라이센스는 전문 표에 없어야 하지만, 잘못 들어간 행이 외래 키로 player_licenses 삭제를 막지 않아야 한다 (QA)
        ProfessionalLicenseSchema.initialize(db);
        license(a, "gathering", 9, 0);
        sql("INSERT INTO professional_license_progress (player_uuid, license_id, grade_code, experience) VALUES (?, 'gathering', 'grade_3', 5)", a.toString());
        sql("INSERT INTO active_professional_licenses (player_uuid, license_id) VALUES (?, 'gathering')", a.toString());

        assertEquals(4, RetiredLicenses.retire(db, "gathering", "시험", 1L));
        assertEquals(0, count("SELECT COUNT(*) FROM player_licenses"));
        assertEquals(1, count("SELECT COUNT(*) FROM retired_license_rows WHERE source_table = 'professional_license_progress' AND grade_code = 'grade_3' AND experience = 5"));
    }

    @Test
    void worksBeforeTheDeliveryTableExists() throws Exception {
        license(a, "gathering", 9, 0);
        assertEquals(2, RetiredLicenses.retire(db, "gathering", "시험", 1L));
        assertEquals(0, count("SELECT COUNT(*) FROM player_licenses"));
    }
}
