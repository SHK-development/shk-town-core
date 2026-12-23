package kr.shkworld.shktown.core.bank;

/**
 * 돈 이동 장부의 종류 (bank.md 3장 표). 표시 이름은 {@code messages.yml}의 {@code bank.kind.<이름>}이다.
 * DB에는 이름 그대로 저장하므로 이름을 바꾸지 않는다 (추가만 한다).
 */
public enum LedgerKind {
    WAGE_PARTTIME, WAGE_CIVIL, DELIVERY, EXCHANGE, SHOP_BUY, SHOP_SELL, STORE_SELL, PAWN_SELL, PAWN_BUY,
    WORKBENCH_FEE, LICENSE_PROMOTION, LICENSE_PURCHASE, ITEM_PURCHASE, SETTLEMENT_GRANT, TRANSFER_OUT, TRANSFER_IN,
    DEATH_PENALTY, ADMIN, TRADE, VOTE_REWARD, OTHER, MEDICAL_FEE, MEDICAL_SHARE, TRANSIT_FARE, REPAIR_FEE, POLICE_TELEPORT_FEE,
    PAWN_APPRAISAL, LOOT_BOX;

    /** DB 값 → 종류. 모르는 값(이후 버전에서 추가된 종류 등)은 비어 있다. */
    public static java.util.Optional<LedgerKind> of(String name) {
        for (var kind : values()) {
            if (kind.name().equals(name)) {
                return java.util.Optional.of(kind);
            }
        }
        return java.util.Optional.empty();
    }
}
