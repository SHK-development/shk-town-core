package kr.shkworld.shktown.persistence.license;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;

public final class LifeLicenseSchema {
    private LifeLicenseSchema() {}

    public static void initialize(DataSource dataSource) throws IOException, SQLException {
        SqlSchema.run(dataSource, List.of("/db/player_licenses.sql", "/db/life_license_progress.sql"));
    }
}
