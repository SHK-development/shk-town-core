package kr.shkworld.shktown.service.workbench;

import org.bukkit.inventory.ItemStack;

import java.util.Map;

/**
 * 작업대 한 회차가 재료를 꺼내고 결과물을 넣는 곳. 기본은 플레이어 인벤토리({@link PlayerStock}, 공통 작업대 S16·POL-054)이고,
 * 요리 조리대는 플레이어가 올려놓은 투입물({@link SlotStock}, COOK-REQ-010~012)을 쓴다. 판정·파괴·경험치·추가 획득은
 * 어느 쪽이든 {@link WorkbenchEngine}의 같은 회차 처리를 탄다. 메인 스레드에서만 쓴다.
 */
public interface WorkbenchStock {
    /** 재료 ID별 수량이 모두 있는가. */
    boolean has(Map<String, Integer> items);

    /** 재료를 뺀다 ({@link #has}로 확인한 뒤 부른다). 받은 맵은 바꾸지 않는다. */
    void take(Map<String, Integer> items);

    /** 결과물을 모두 받을 자리가 있는가. 아무것도 바꾸지 않는다. */
    boolean canReceive(ItemStack... items);

    /** 결과물을 넣는다 ({@link #canReceive}로 확인한 뒤 부른다). */
    void give(ItemStack item);

    /** 재료 표시용 ID별 보유 수량. */
    Map<String, Integer> owned();
}
