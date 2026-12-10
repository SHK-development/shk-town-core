package kr.shkworld.shktown.runtimetests;

import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.BuyProductMethod;
import cn.superiormc.ultimateshop.methods.Product.SellProductMethod;
import cn.superiormc.ultimateshop.objects.buttons.ObjectItem;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * 샌드박스 전용 상점 {@code probe}의 {@code stone}(구매 10 / 판매 5, Vault) 거래를 UltimateShop 공개 메서드로 직접 실행한다.
 * GUI 클릭 경로가 아니다 (자산 이동 지점은 같다: market.md 4.4). 메인 스레드에서만 호출한다.
 */
final class Shop {
    static final double BUY = 10;
    static final double SELL = 5;

    private Shop() {}

    /** 서버 재고 1개짜리 상품({@code shk-refill}) 구매. */
    static String buyLimited(Player player) {
        return BuyProductMethod.startBuy(product("limited"), player, true).getStatus().name();
    }

    private static ObjectItem stone() {
        return product("stone");
    }

    private static ObjectItem product(String id) {
        var shop = ConfigManager.configManager.getShop("probe");
        if (shop == null) {
            throw new IllegalStateException("샌드박스 상점 probe가 없음");
        }
        return shop.getProduct(id);
    }

    static String buy(Player player) {
        return BuyProductMethod.startBuy(stone(), player, true).getStatus().name();
    }

    static String sell(Player player) {
        return SellProductMethod.startSell(stone(), player, true).getStatus().name();
    }

    /** 수량 지정 판매 (최대 amount개). */
    static String sell(Player player, int amount) {
        return SellProductMethod.startSell(stone(), player, true, false, amount).getStatus().name();
    }

    static int stones(Player player) {
        int total = 0;
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == Material.STONE) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    static void giveStones(Player player, int amount) {
        int left = amount;
        while (left > 0) {
            int n = Math.min(64, left);
            player.getInventory().addItem(new ItemStack(Material.STONE, n));
            left -= n;
        }
    }
}
