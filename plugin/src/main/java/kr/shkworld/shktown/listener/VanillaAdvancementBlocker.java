package kr.shkworld.shktown.listener;

import com.destroystokyo.paper.event.player.PlayerAdvancementCriterionGrantEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerRecipeDiscoverEvent;

/**
 * 바닐라 발전 과제와 레시피 해금을 모두 막는다 (POLICIES-POL-067, 개발자 확정 2026-12-16: 레시피 해금 포함 전부 제거).
 *
 * <p>1차 차단은 서버 설정 {@code spigot.yml advancements.disabled: ['*']}이다. Spigot 이슈(SPIGOT-5885·6294·6599)에
 * 설정만으로는 완료 이벤트·표시가 남는 사례가 있어 여기서 한 번 더 막는다.
 * <ul>
 *   <li>기준 달성: {@code minecraft:} 발전 과제의 기준(criterion) 지급을 취소한다. 완료되지 않으므로 토스트·채팅·보상(레시피 포함)이 없다.</li>
 *   <li>레시피 해금: {@code minecraft:} 레시피 발견을 취소한다 (레시피 책 토스트 없음). 조합 자체는 doLimitedCrafting이 꺼져 있어 그대로 된다.</li>
 *   <li>그래도 완료된 경우(다른 플러그인의 직접 지급 등) 채팅 알림을 지운다.</li>
 * </ul>
 * {@code minecraft} 외 네임스페이스(자체 작업대·CraftEngine 레시피·향후 자체 업적)는 건드리지 않는다.
 */
public final class VanillaAdvancementBlocker implements Listener {
    static boolean vanilla(NamespacedKey key) {
        return key != null && NamespacedKey.MINECRAFT.equals(key.getNamespace());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCriterion(PlayerAdvancementCriterionGrantEvent event) {
        if (vanilla(event.getAdvancement().getKey())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onRecipe(PlayerRecipeDiscoverEvent event) {
        if (vanilla(event.getRecipe())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDone(PlayerAdvancementDoneEvent event) {
        if (vanilla(event.getAdvancement().getKey())) {
            event.message(null);
        }
    }
}
