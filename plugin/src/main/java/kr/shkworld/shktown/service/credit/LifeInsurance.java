package kr.shkworld.shktown.service.credit;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.entity.Player;

/**
 * 생명보험(의료보험, POL-045) 아이템 소모 (크레딧 기획서 §3.마). 사망할 때 기본 인벤토리(핫바·가방 36칸)에 보험이 있으면
 * 1개를 쓰고 사망 패널티를 면제한다. 기절만으로는 쓰지 않는다. 엔더창고·프리미엄 엔더창고·추가 인벤토리에 든 보험은 보지
 * 않는다(§3.마.e 나·다, PREMIUM-REQ-006).
 *
 * <p>연결: feat/hunger의 {@code DeathInsurance} 훅(사망 페널티 직전, 메인 스레드)에
 * {@code id -> { var p = server.getPlayer(id); return p != null && LifeInsurance.consume(p); }}로 넘긴다. 훅이 병합되기 전에는
 * 쓰이지 않는다.
 */
public final class LifeInsurance {
    /** 크레딧 상점 기본 상품과 같은 ID (items.md 140). */
    public static final String ITEM = "shktown:service_life_insurance";

    private LifeInsurance() {}

    /** 보험 1개를 쓰면 true (그 사망은 페널티 면제). 없으면 아무것도 바꾸지 않고 false. 메인 스레드. */
    public static boolean consume(Player player) {
        var inventory = player.getInventory();
        var contents = inventory.getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            var stack = contents[slot];
            if (stack == null || !ITEM.equals(CustomItems.id(stack))) {
                continue;
            }
            if (stack.getAmount() <= 1) {
                inventory.clear(slot);
            } else {
                stack.setAmount(stack.getAmount() - 1);
                inventory.setItem(slot, stack);
            }
            return true;
        }
        return false;
    }
}
