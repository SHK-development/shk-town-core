package kr.shkworld.shktown.persistence.schema;

import java.sql.SQLException;
import java.util.Objects;

/**
 * 스키마 이전 한 건. 버전은 1부터 빠짐없이 오른다. 한 번 배포된 이전은 고치지 않고 새 버전을 더한다.
 *
 * <p>변경은 {@link SchemaChange}가 주는 안전한 작업(표·열·색인 추가, CHECK 제약 제거)으로만 한다. 행을 바꾸거나 지우는
 * 작업은 여기서 하지 않는다: 그런 변경은 백업과 운영 승인을 거치는 별도 절차로 한다 (docs/ARCHITECTURE.md 5.2 "스키마 버전").
 */
public record Migration(int version, String description, Step step) {
    public Migration {
        if (version < 1) {
            throw new IllegalArgumentException("이전 버전은 1 이상이어야 합니다: " + version);
        }
        Objects.requireNonNull(step, "step");
        if (description == null || description.isBlank() || description.length() > 200) {
            throw new IllegalArgumentException("이전 설명은 1~200자여야 합니다: v" + version);
        }
    }

    @FunctionalInterface
    public interface Step {
        void apply(SchemaChange change) throws SQLException;
    }
}
