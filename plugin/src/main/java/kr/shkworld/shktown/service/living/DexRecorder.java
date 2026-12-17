package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.persistence.living.DexContent;

import java.util.Map;
import java.util.UUID;

/**
 * 생활 도감 기록 창구 (core/life-dex.md). 콘텐츠는 보상을 지급한 뒤 한 번 부르기만 한다. 호출은 메인 스레드에서 해도 되고
 * (DB는 비동기로 쓴다), 기록이 실패해도 예외가 나가지 않으므로 콘텐츠와 보상은 막히지 않는다.
 * 기록을 끈 상태(테이블 없음 등)는 {@link #NONE}.
 */
@FunctionalInterface
public interface DexRecorder {
    DexRecorder NONE = (player, content, success, items) -> { };

    /**
     * 시도 1회를 기록한다.
     *
     * @param success 성공이면 성공 수도 1 더한다. 실패 개념이 없는 콘텐츠(채집·수확)는 늘 true로 부른다.
     * @param items   실제로 지급한 아이템 ID → 수량. 비어 있어도 된다.
     */
    void record(UUID player, DexContent content, boolean success, Map<String, Integer> items);

    /** 지급한 아이템 묶음을 CraftEngine 아이템 ID별 수량으로 합친다. CraftEngine 아이템이 아닌 것은 건너뛴다. */
    static Map<String, Integer> amounts(Iterable<org.bukkit.inventory.ItemStack> stacks) {
        var amounts = new java.util.TreeMap<String, Integer>();
        for (var stack : stacks) {
            var id = kr.shkworld.shktown.integration.craftengine.CustomItems.id(stack);
            if (!id.isEmpty() && stack.getAmount() > 0) {
                amounts.merge(id, stack.getAmount(), Integer::sum);
            }
        }
        return amounts;
    }
}
