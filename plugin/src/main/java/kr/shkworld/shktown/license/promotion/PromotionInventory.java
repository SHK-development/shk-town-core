package kr.shkworld.shktown.license.promotion;

import java.util.Map;

/** 승급 재료를 다루는 Bukkit 경계. 메인 스레드에서만 호출한다. */
public interface PromotionInventory {
    boolean online();

    /** @param materials 아이템 ID → 수량 */
    boolean has(Map<String, Integer> materials);

    void take(Map<String, Integer> materials);

    /** 차감 결과를 디스크에 즉시 저장한다 (economy.md 8.2: 저장하지 않으면 강제 종료 시 재료가 되돌아온다). */
    void save();
}
