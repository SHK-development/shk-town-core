package kr.shkworld.shktown.core.credit;

import java.util.List;

/**
 * 크레딧 상점 상품 하나 (크레딧 기획서 §3.다·마·사). 가격과 수량은 설정 {@code credit-shop.products}로 바꾼다.
 *
 * @param key    명령·자리표시자에 쓰는 ID (영문 소문자·숫자·밑줄)
 * @param name   표시 이름
 * @param price  가격 CD
 * @param kind   지급 방식
 * @param itemId {@link Kind#ITEM}이면 아이템 ID, 아니면 빈 값
 * @param amount 지급 수량 (아이템 수 또는 도전권 수)
 * @param onSale 팔고 있는가. 쓸 수 없는 상품은 끄고 목록에 "준비 중"으로 보인다 (PM 2026-12-17: 추가 인벤토리 전 확장권)
 */
public record CreditProduct(String key, String name, long price, Kind kind, String itemId, int amount, boolean onSale) {
    public enum Kind {
        /** 선물함으로 아이템을 보낸다 (확장권·생명보험). */
        ITEM,
        /** 도축 추가 도전권을 더한다 (하루 입장 3회 뒤 자동 사용, SLAUGHTER-DEC-007). */
        SLAUGHTER_PASSES
    }

    /** 선물함 한 건의 최대 수량 (gift_boxes CHECK). */
    public static final int MAX_ITEM_AMOUNT = 64;

    public CreditProduct {
        if (key == null || !key.matches("[a-z0-9_]{1,24}")) {
            throw new IllegalArgumentException("상품 ID는 영문 소문자·숫자·밑줄 1~24자여야 합니다: " + key);
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("상품 이름이 비었습니다: " + key);
        }
        if (price < 1 || amount < 1) {
            throw new IllegalArgumentException("가격과 수량은 1 이상이어야 합니다: " + key);
        }
        if (kind == Kind.ITEM && (itemId == null || !itemId.contains(":") || amount > MAX_ITEM_AMOUNT)) {
            throw new IllegalArgumentException("아이템 상품은 아이템 ID(네임스페이스:이름)와 수량 1~" + MAX_ITEM_AMOUNT
                    + "이 필요합니다: " + key);
        }
        itemId = kind == Kind.ITEM ? itemId : "";
    }

    /**
     * 기획서 표의 기본 상품. 설정이 없을 때 쓴다. 이미 있는 상품(슬롯·창고 확장, 프리미엄)은 각자의 명령에 있다.
     * 확장권은 추가 인벤토리 런타임 확인 뒤 PM 승인으로 켠다. 생명보험은 사망 처리(공통 체력)에 연결되기 전까지 끈다
     * (QA 2026-12-17: 효과 없이 CD만 빠지는 판매 금지).
     */
    public static List<CreditProduct> defaults() {
        return List.of(
                new CreditProduct("inventory_expand_1", "인벤토리 1줄 확장권", 1_600, Kind.ITEM,
                        "shktown:service_inventory_expand_1", 1, false),
                new CreditProduct("inventory_expand_2", "인벤토리 2줄 확장권", 2_700, Kind.ITEM,
                        "shktown:service_inventory_expand_2", 1, false),
                new CreditProduct("inventory_expand_4", "인벤토리 4줄 확장권", 5_200, Kind.ITEM,
                        "shktown:service_inventory_expand_4", 1, false),
                new CreditProduct("life_insurance", "생명보험 10개", 300, Kind.ITEM, "shktown:service_life_insurance", 10, false),
                new CreditProduct("slaughter_pass_5", "도축 추가 도전권 5장", 500, Kind.SLAUGHTER_PASSES, "", 5, true),
                new CreditProduct("slaughter_pass_10", "도축 추가 도전권 10장", 900, Kind.SLAUGHTER_PASSES, "", 10, true));
    }
}
