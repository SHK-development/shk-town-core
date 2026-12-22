package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.TutorialLicenseGrantSettings;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class TutorialLicenseGrantService {
    private final DataSource dataSource;
    private final LifeLicenseRepository licenses;
    private volatile TutorialLicenseGrantSettings settings;

    public TutorialLicenseGrantService(DataSource dataSource, LifeLicenseRepository licenses, TutorialLicenseGrantSettings settings) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.licenses = Objects.requireNonNull(licenses);
        this.settings = Objects.requireNonNull(settings);
    }

    /** 다시 읽기(/shktown reload config). */
    public void reload(TutorialLicenseGrantSettings settings) {
        this.settings = Objects.requireNonNull(settings);
    }

    public TutorialLicenseGrantSettings settings() {
        return settings;
    }

    /**
     * 설정된 최초 자격을 없는 것만 지급한다.
     *
     * @return 이번에 새로 지급한 자격 (설정 순서). 모두 이미 있었으면 빈 목록
     */
    public List<LicenseType> grantInitialLicense(UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId);
        if (settings.types().isEmpty()) {
            return List.of();
        }

        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                var granted = grantInitialLicense(connection, playerId);
                connection.commit();
                return granted;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    public List<LicenseType> grantInitialLicense(Connection connection, UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId);

        if (connection.getAutoCommit()) {
            throw new IllegalStateException("최초 자격 지급에는 트랜잭션이 필요합니다.");
        }

        var settings = this.settings;
        var granted = new ArrayList<LicenseType>();
        for (var type : settings.types()) {
            if (licenses.grantIfMissing(connection, playerId, type, settings.initialGrade(), settings.initialExperience())) {
                granted.add(type);
            }
        }
        return List.copyOf(granted);
    }
}
