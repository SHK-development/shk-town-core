package kr.shkworld.shktown.persistence.alpha;

import kr.shkworld.shktown.core.alpha.ConfigVersion;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * 설정 스냅샷 (POL-110 D): 기동·재적용 때 설정 파일의 해시·적용 값·원문을 남긴다. 추가만 하고 고치거나 지우지 않는다.
 * commit/rollback은 호출자가 한다.
 */
public final class ConfigSnapshotStorage {
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/config_snapshots.sql"));
    }

    /** @param cause 남긴 계기 ({@code boot}·{@code reload}) */
    public void insert(Connection connection, long takenAt, String cause, ConfigVersion version) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO config_snapshots"
                + " (taken_at, name, cause, sha256, applied, content) VALUES (?, ?, ?, ?, ?, ?)")) {
            statement.setLong(1, takenAt);
            statement.setString(2, version.name());
            statement.setString(3, cause);
            statement.setString(4, version.sha256());
            statement.setString(5, version.appliedText());
            statement.setString(6, version.storedContent());
            statement.executeUpdate();
        }
    }
}
