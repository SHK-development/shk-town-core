package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * 운영진 생활 라이센스 지급 (LICENSE-REQ-010의 테스트 경로, POLICIES-POL-022). 정상 취득(NPC)을 우회하는 별도 경로이며
 * 이미 가진 라이센스의 등급·경험치는 바꾸지 않는다 (중복 지급·진행도 초기화 없음).
 */
public final class LifeLicenseGrant {
    public enum Result { GRANTED, ALREADY_OWNED }

    public static final int INITIAL_GRADE = 9;

    private final LifeLicenseRepository licenses;

    public LifeLicenseGrant(LifeLicenseRepository licenses) {
        this.licenses = licenses;
    }

    /** 지급과 같은 트랜잭션에서 커밋 직전에 할 일 (관리 행위 기록, POL-101). 실패하면 지급도 되돌린다. */
    @FunctionalInterface
    public interface BeforeCommit {
        void run(Connection connection) throws SQLException;
    }

    public Result grant(Connection connection, UUID player, LicenseType type) throws SQLException {
        return grant(connection, player, type, c -> { });
    }

    public Result grant(Connection connection, UUID player, LicenseType type, BeforeCommit beforeCommit)
            throws SQLException {
        if (type.getCategory() != LicenseCategory.LIFE) {
            throw new IllegalArgumentException("생활 라이센스만 지급할 수 있습니다: " + type.getId());
        }
        connection.setAutoCommit(false);
        try {
            if (licenses.findProgress(connection, player, type).isPresent()) {
                connection.rollback();
                return Result.ALREADY_OWNED;
            }
            licenses.grantIfMissing(connection, player, type, INITIAL_GRADE, 0);
            beforeCommit.run(connection);
            connection.commit();
            return Result.GRANTED;
        } catch (SQLException | RuntimeException error) {
            connection.rollback();
            throw error;
        }
    }
}
