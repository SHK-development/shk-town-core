package kr.shkworld.shktown.persistence.schema;

import java.sql.SQLException;

/**
 * 스키마 이전이 끝나지 못했다: 다른 서버가 잠금을 오래 쥐고 있거나, 잠금을 확인하지 못했거나, 이전 한 건이 실패했다.
 * 호출하는 쪽은 DB 기능을 시작하지 않는다(fail-closed). 설정 오류·일반 DB 오류와 로그를 구분하려고 따로 둔다 (T-CORE-019 QA 경미).
 */
public final class SchemaMigrationException extends SQLException {
    SchemaMigrationException(String message) {
        super(message);
    }

    SchemaMigrationException(String message, Throwable cause) {
        super(message, cause);
    }
}
