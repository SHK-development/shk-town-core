package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * 도축 입장권 아이템 ({@code shktown:slaughter_ticket}). 기본·추가 입장권은 같은 아이템이고 구매 경로(가격·일일 한도)만 다르다.
 *
 * <p><b>거래 가능</b> (개발자 결정 2026-12-16: 기획서의 거래·공유 불가 표기는 작성 오류). 새로 지급하는 입장권에는 소유자·거래 불가
 * 표식을 붙이지 않고, 입장은 인벤토리에 있는 입장권을 누가 샀든 센다. 이전에 지급된 입장권은 PDC {@code shktown:ticket_owner}와
 * 거래 불가 표식이 남아 있지만 {@code Untradable#is}가 그 표식을 무시하므로 아이템을 바꾸지 않고도 거래·사용할 수 있다
 * (아이템 데이터 일괄 변환은 하지 않는다: 실제 데이터 변경은 별도 승인). 일일 구매 한도·입장 횟수·가격은 그대로다.
 */
final class SlaughterTickets {
    static final String ITEM = "shktown:slaughter_ticket";

    private SlaughterTickets() {}

    /** 입장권 count장. 아이템이 등록되지 않았으면 IllegalStateException. */
    static ItemStack create(int count) {
        return CustomItems.create(ITEM, count);
    }

    static boolean isTicket(ItemStack stack) {
        return ITEM.equals(CustomItems.id(stack));
    }

    /** 플레이어가 가진 입장권 수 (구매자와 무관, 이전 형식 포함). */
    static int owned(Player player) {
        int count = 0;
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack != null && isTicket(stack)) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    /** 가진 입장권을 count장 차감한다. 모자라면 아무것도 바꾸지 않고 false. */
    static boolean take(Player player, int count) {
        if (owned(player) < count) {
            return false;
        }
        var inventory = player.getInventory();
        var contents = inventory.getStorageContents();
        int left = count;
        for (int slot = 0; slot < contents.length && left > 0; slot++) {
            var stack = contents[slot];
            if (stack == null || !isTicket(stack)) {
                continue;
            }
            int taken = Math.min(left, stack.getAmount());
            left -= taken;
            if (taken == stack.getAmount()) {
                inventory.clear(slot);
            } else {
                stack.setAmount(stack.getAmount() - taken);
                inventory.setItem(slot, stack);
            }
        }
        return true;
    }

    /** count장을 한 번에 받을 빈 공간이 있는가 (출금 전에 확인한다). */
    static boolean hasRoom(Player player, int count) {
        return CustomItems.canReceive(player, create(count));
    }

    /** 공간 검증을 통과한 뒤 호출한다. 그래도 넘치는 양은 발밑에 드롭하고 그 수를 돌려준다 (정상이면 0). */
    static int give(Player player, int count) {
        return CustomItems.give(player, create(count));
    }
}
