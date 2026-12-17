package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;

/**
 * 도축 추가 도전권 아이템 ({@code shktown:slaughter_ticket_extra}, SLTITEM-REQ-001). 하루 입장 횟수와 예전 DB 도전권 잔액을
 * 다 쓴 뒤 입장할 때 1장이 든다. 동물 입장권을 대신하지 않는다.
 *
 * <p>판정은 CraftEngine 아이템 ID로만 한다 (이름·Lore 금지). 소유자·거래 불가 표식은 없고 거래·상자 보관이 된다.
 * 모든 메서드는 가방을 읽거나 바꾸므로 메인 스레드에서만 부른다.
 */
public final class SlaughterExtraTickets {
    public static final String ITEM = "shktown:slaughter_ticket_extra";

    private SlaughterExtraTickets() {}

    /** 도전권 count장. 아이템이 등록되지 않았으면 IllegalStateException. */
    public static ItemStack create(int count) {
        return CustomItems.create(ITEM, count);
    }

    /** 가방(저장 칸)에 있는 도전권 수. */
    public static int owned(Player player) {
        return CustomItems.count(player, ITEM);
    }

    /** 도전권 count장을 차감한다. 모자라면 아무것도 바꾸지 않고 false. */
    public static boolean take(Player player, int count) {
        if (owned(player) < count) {
            return false;
        }
        Map<String, Integer> needed = new HashMap<>();
        needed.put(ITEM, count);
        CustomItems.take(player, needed);
        return true;
    }

    /** count장을 한 번에 받을 빈 공간이 있는가 (운영진 지급은 공간이 없으면 지급하지 않는다). */
    public static boolean hasRoom(Player player, int count) {
        return CustomItems.canReceive(player, create(count));
    }

    /** 지급한다. 공간 검증을 통과한 뒤에도 넘치는 양은 발밑에 드롭하고 그 수를 돌려준다 (정상이면 0). */
    public static int give(Player player, int count) {
        return CustomItems.give(player, create(count));
    }
}
