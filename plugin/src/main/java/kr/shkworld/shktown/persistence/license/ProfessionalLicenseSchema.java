package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;

/** 전문 라이선스 테이블 (LICENSE-REQ-026). 없을 때만 만든다. player_licenses는 생활 스키마가 만든다. */
public final class ProfessionalLicenseSchema {
    private ProfessionalLicenseSchema() {}

    public static void initialize(DataSource dataSource) throws IOException, SQLException {
        SqlSchema.run(dataSource, List.of("/db/player_licenses.sql", "/db/professional_license_slots.sql",
                "/db/professional_license_progress.sql", "/db/active_professional_licenses.sql"));
    }
}
