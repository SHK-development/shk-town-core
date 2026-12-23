package kr.shkworld.shktown.core.credit;

import java.util.List;

/**
 * 크레딧 상점 상품 하나 (크레딧 기획서 §3.다·마·사). 가격과 수량은 설정 {@code credit-shop.products}로 바꾼다.
 *
 * @param key    명령·자리표시자에 쓰는 ID (영문 소문자·숫자·밑줄)
 * @param name   표시 이름
 * @param price  가격 CD
 * @param itemId 선물함으로 보낼 아이템 ID (CraftEngine 네임스페이스:이름). 모든 상품이 아이템이다
 * @param amount 지급 수량 (아이템 수, 선물함 한 건 최대 {@link #MAX_ITEM_AMOUNT})
 * @param onSale 팔고 있는가. 쓸 수 없는 상품은 끄고 목록에 "준비 중"으로 보인다 (PM 2026-12-17: 추가 인벤토리 전 확장권)
 */
public record CreditProduct(String key, String name, long price, String itemId, int amount, boolean onSale) {
    /** 도축 추가 도전권 아이템 (SLTITEM-REQ-001). 예전 설정의 {@code kind: SLAUGHTER_PASSES} 상품이 가리키는 아이템이기도 하다. */
    public static final String SLAUGHTER_EXTRA_TICKET = "shktown:slaughter_ticket_extra";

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
        if (itemId == null || !itemId.contains(":") || amount > MAX_ITEM_AMOUNT) {
            throw new IllegalArgumentException("아이템 상품은 아이템 ID(네임스페이스:이름)와 수량 1~" + MAX_ITEM_AMOUNT
                    + "이 필요합니다: " + key);
        }
    }

    /**
     * 기획서 표의 기본 상품. 설정이 없을 때 쓴다. 이미 있는 상품(슬롯·창고 확장, 프리미엄)은 각자의 명령에 있다.
     * 확장권은 판매한다(개발자 결정 2026-12-18, POL-095 ②). 의료보험(POL-045, ID는 옛 이름 유지)은 사망 페널티에
     * 연결됐고, 보험 사망 경로 L3 확인 뒤 PM이 켠다.
     */
    public static List<CreditProduct> defaults() {
        return List.of(
                new CreditProduct("inventory_expand_1", "인벤토리 1줄 확장권", 1_600,
                        "shktown:service_inventory_expand_1", 1, true),
                new CreditProduct("inventory_expand_2", "인벤토리 2줄 확장권", 2_700,
                        "shktown:service_inventory_expand_2", 1, true),
                new CreditProduct("inventory_expand_4", "인벤토리 4줄 확장권", 5_200,
                        "shktown:service_inventory_expand_4", 1, true),
                new CreditProduct("life_insurance", "의료보험 10개", 300, "shktown:service_life_insurance", 10, false),
                new CreditProduct("slaughter_pass_5", "도축 추가 도전권 5장", 500, SLAUGHTER_EXTRA_TICKET, 5, true),
                new CreditProduct("slaughter_pass_10", "도축 추가 도전권 10장", 900, SLAUGHTER_EXTRA_TICKET, 10, true),
                new CreditProduct("equipment_revival", "장비 부활권", 500, "shktown:equipment_revival", 1, false));
    }
}
