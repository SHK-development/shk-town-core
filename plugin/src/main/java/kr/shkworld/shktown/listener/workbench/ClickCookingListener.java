package kr.shkworld.shktown.listener.workbench;

import kr.shkworld.shktown.service.workbench.ClickCookingBoard;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.function.Predicate;

/**
 * 도마·믹싱볼 우클릭 투입 (COOK-REQ-010): 재료를 들고 우클릭하면 올리고, 웅크리고 우클릭하면 올린 재료를 돌려받는다.
 * 좌클릭 횟수 세기는 {@link WorkbenchListener#onLeftClick}(HIGH)가 하고, 여기서는 그 앞(레시피 맞춤)과 뒤(이유 안내·표시)만 맡는다.
 */
public final class ClickCookingListener implements Listener {
    private final ClickCookingBoard board;
    private final Predicate<ItemStack> handledElsewhere;

    private final Predicate<Player> personFirst;

    /**
     * @param handledElsewhere 손에 든 아이템을 다른 기능이 우클릭으로 쓰면 true (자격증 장착)
     * @param personFirst 조리대 앞에 선 사람을 누른 우클릭이면 true (프로필)
     */
    public ClickCookingListener(ClickCookingBoard board, Predicate<ItemStack> handledElsewhere, Predicate<Player> personFirst) {
        this.personFirst = personFirst;
        this.board = board;
        this.handledElsewhere = handledElsewhere;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null || personFirst.test(event.getPlayer())) {
            return;
        }
        var block = event.getClickedBlock();
        board.boardAt(block).ifPresent(placed -> {
            if (event.getHand() != EquipmentSlot.HAND) {
                event.setCancelled(true); // 보조 손 이벤트가 블록의 원래 동작을 여는 것을 막는다
                return;
            }
            if (handledElsewhere.test(event.getPlayer().getInventory().getItemInMainHand())) {
                return;
            }
            event.setCancelled(true);
            board.rightClick(event.getPlayer(), placed, block);
        });
    }

    /** 엔진의 클릭 처리(HIGH) 전에: 올린 재료에 맞춰 레시피를 다시 확정한다. */
    @EventHandler(priority = EventPriority.NORMAL)
    public void beforeLeftClick(PlayerInteractEvent event) {
        if (isLeftClick(event)) {
            board.beforeLeftClick(event.getPlayer(), event.getClickedBlock());
        }
    }

    /** 엔진의 클릭 처리 뒤에: 처리됐으면(취소됨) 표시를 갱신하고, 아니면 조리할 수 없는 이유를 알린다. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void afterLeftClick(PlayerInteractEvent event) {
        if (isLeftClick(event)) {
            var block = event.getClickedBlock();
            board.boardAt(block).ifPresent(placed -> board.afterLeftClick(event.getPlayer(), block, placed, event.isCancelled()));
        }
    }

    private boolean isLeftClick(PlayerInteractEvent event) {
        return event.getAction() == Action.LEFT_CLICK_BLOCK && event.getHand() == EquipmentSlot.HAND
                && event.getClickedBlock() != null && board.boardAt(event.getClickedBlock()).isPresent();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        board.quit(event.getPlayer().getUniqueId());
    }
}
