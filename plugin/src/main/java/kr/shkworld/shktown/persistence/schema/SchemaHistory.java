package kr.shkworld.shktown.persistence.schema;

import java.util.List;

/**
 * 스키마 이전 목록. 기존 표의 모양을 바꿀 때만 여기에 다음 번호로 더한다(새 표는 {@code db/*.sql}만 추가하면 된다).
 * 이미 배포한 항목은 고치거나 지우지 않는다. 규칙은 docs/ARCHITECTURE.md 5.2 "스키마 버전".
 */
public final class SchemaHistory {
    private SchemaHistory() {}

    public static final List<Migration> MIGRATIONS = List.of(
            new Migration(1, "국고 적자 허용: S14 treasury_accounts의 balance >= 0 제약 제거",
                    change -> change.dropCheck("treasury_accounts", "chk_treasury_balance")),
            new Migration(2, "심을 때 씨앗을 돌려받은 작물 표시: farm_crops.seed_kept",
                    change -> change.addColumn("farm_crops", "seed_kept", "BOOLEAN NOT NULL DEFAULT FALSE")));
}
