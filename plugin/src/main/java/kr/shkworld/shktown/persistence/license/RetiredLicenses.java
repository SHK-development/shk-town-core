package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * 폐지한 라이센스 ID의 DB 행을 보관 표({@code retired_license_rows})로 옮기고 지운다. 기동 때마다 부르며 남은 행이 없으면
 * 아무것도 하지 않는다(여러 환경에서 같은 결과). 보관과 삭제는 한 트랜잭션이다.
 *
 * <p>대상은 {@link #STEPS} 순서(외래 키가 player_licenses를 가리키는 표부터). 생활 라이센스는 전문 라이센스 표에 행이 없어야 하지만,
 * 잘못 들어간 행이 있어도 player_licenses 삭제가 외래 키로 막히지 않게 함께 옮긴다 (QA 2026-12-16).
 */
public final class RetiredLicenses {
    /** @param columns 키 밖에 보관할 열 (보관 표와 원래 표의 열 이름이 같다) */
    private record Step(String table, String columns, boolean optional) {}

    private static final List<Step> STEPS = List.of(
            new Step("active_professional_licenses", "", true),
            new Step("professional_license_progress", ", grade_code, experience", true),
            new Step("life_deliveries", ", tier, day_number", true),
            new Step("life_license_progress", ", grade, experience", false),
            new Step("player_licenses", "", false));

    /** 채집 라이센스 (POLICIES-POL-090 OPEN-016·017: 만들지 않는다, 개발자 승인 2026-12-16 행 삭제). */
    public static final String GATHERING = "gathering";

    private RetiredLicenses() {}

    /** @return 옮긴 행 수 (표별 합) */
    public static int retire(DataSource source, String licenseId, String reason, long now) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/retired_license_rows.sql"));
        try (var connection = source.getConnection()) {
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                int moved = 0;
                for (var step : STEPS) {
                    if (step.optional() && !exists(connection, step.table())) {
                        continue;
                    }
                    moved += copy(connection, "INSERT INTO retired_license_rows (source_table, player_uuid, license_id"
                            + step.columns() + ", reason, retired_at) SELECT '" + step.table() + "', player_uuid, license_id"
                            + step.columns() + ", ?, ? FROM " + step.table() + " WHERE license_id = ?", licenseId, reason, now);
                    delete(connection, "DELETE FROM " + step.table() + " WHERE license_id = ?", licenseId);
                }
                connection.commit();
                return moved;
            } catch (SQLException | RuntimeException error) {
                connection.rollback();
                throw error;
            } finally {
                connection.setAutoCommit(auto);
            }
        }
    }

    private static int copy(Connection connection, String sql, String licenseId, String reason, long now) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, reason);
            statement.setLong(2, now);
            statement.setString(3, licenseId);
            return statement.executeUpdate();
        }
    }

    private static void delete(Connection connection, String sql, String licenseId) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, licenseId);
            statement.executeUpdate();
        }
    }

    private static boolean exists(Connection connection, String table) throws SQLException {
        var meta = connection.getMetaData();
        for (var name : List.of(table, table.toUpperCase(java.util.Locale.ROOT))) {
            try (var rows = meta.getTables(connection.getCatalog(), null, name, new String[]{"TABLE"})) {
                if (rows.next()) {
                    return true;
                }
            }
        }
        return false;
    }
}
