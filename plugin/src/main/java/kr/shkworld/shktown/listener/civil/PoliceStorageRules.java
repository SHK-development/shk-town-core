package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.core.civil.PoliceRules.Verdict;
import kr.shkworld.shktown.listener.storage.VirtualStorage;
import org.bukkit.Location;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link PoliceEquipmentListener}의 판정 보조 (QA D-P1·D-P2). {@code InventoryType}처럼 서버 레지스트리가 있어야 초기화되는
 * 클래스를 쓰지 않아 단위 테스트할 수 있다.
 */
final class PoliceStorageRules {
    private PoliceStorageRules() {
    }

    /** 플레이어를 홀더로 둔 창은 다른 플러그인의 메뉴일 수 있어 엔티티에서 뺀다 (엔더 상자는 종류로 따로 본다). */
    static boolean isStorageHolder(InventoryHolder holder) {
        return holder instanceof BlockInventoryHolder || holder instanceof DoubleChest || holder instanceof VirtualStorage
                || (holder instanceof Entity && !(holder instanceof HumanEntity));
    }

    /** {@code DoubleChest.getLeftSide()/getRightSide()}는 인벤토리가 아니라 상자 블록 상태({@link Chest}) 홀더를 돌려준다 (QA D-P2). */
    static List<Location> doubleChestLocations(InventoryHolder left, InventoryHolder right) {
        var result = new ArrayList<Location>(2);
        if (left instanceof Chest chest) {
            result.add(chest.getLocation());
        }
        if (right instanceof Chest chest) {
            result.add(chest.getLocation());
        }
        return result;
    }

    static Verdict noKick(Verdict verdict) {
        return verdict == Verdict.CANCEL_AND_KICK ? Verdict.CANCEL : verdict;
    }

    /** 커서의 아이템을 클릭한 칸(또는 그 칸의 묶음 주머니)에 넣는 동작. */
    static boolean placesCursor(InventoryAction action) {
        return switch (action) {
            case PLACE_ALL, PLACE_SOME, PLACE_ONE, SWAP_WITH_CURSOR, PLACE_ALL_INTO_BUNDLE, PLACE_SOME_INTO_BUNDLE -> true;
            default -> false;
        };
    }

    /** 핫바 숫자키·보조 손 교체로 핫바 아이템을 클릭한 칸에 넣는 동작. */
    static boolean swapsHotbar(InventoryAction action) {
        return action == InventoryAction.HOTBAR_SWAP || action == InventoryAction.HOTBAR_MOVE_AND_READD;
    }

    /** 묶음 주머니(색깔별 포함). */
    static boolean isBundle(ItemStack item) {
        return item != null && item.getType().name().endsWith("BUNDLE");
    }
}
