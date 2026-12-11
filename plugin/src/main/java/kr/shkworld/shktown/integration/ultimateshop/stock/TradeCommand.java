package kr.shkworld.shktown.integration.ultimateshop.stock;

import cn.superiormc.ultimateshop.api.ShopHelper;
import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.BuyProductMethod;
import cn.superiormc.ultimateshop.methods.Product.SellProductMethod;
import cn.superiormc.ultimateshop.methods.ProductTradeStatus;
import cn.superiormc.ultimateshop.objects.ObjectShop;
import cn.superiormc.ultimateshop.objects.buttons.ObjectItem;
import kr.shkworld.shktown.integration.placeholder.ShopPlaceholders;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

/**
 * {@code shkshoptrade <플레이어> <buy|sell|sellall> <상점> <상품> [수량]} (콘솔 전용).
 *
 * <p>거래는 UltimateShop의 {@code shop quickbuy|quicksell}과 같은 메서드가 한다. 이 명령은
 * 그 반환값을 {@link TradeResults}에 남겨 화면이 실제 결과를 보여 줄 수 있게 한다.
 */
final class TradeCommand implements CommandExecutor {

    private final ShopPlaceholders placeholders;
    private final TradeResults results;

    TradeCommand(ShopPlaceholders placeholders, TradeResults results) {
        this.placeholders = placeholders;
        this.results = results;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) || args.length < 4) {
            return true;
        }

        Player player = Bukkit.getPlayerExact(args[0]);

        if (player == null) {
            return true;
        }

        // 실행 중 예외가 나도 이전 거래 결과가 화면에 남지 않게 먼저 덮어쓴다.
        results.put(player.getUniqueId(), TradeResults.Result.failed("error"));
        results.put(player.getUniqueId(), trade(player, args));

        return true;
    }

    private TradeResults.Result trade(Player player, String[] args) {
        ObjectShop shop = ConfigManager.configManager.getShop(args[2]);
        ObjectItem item = shop == null ? null : shop.getProductNotHidden(player, args[3]);

        if (item == null) {
            return TradeResults.Result.failed("error");
        }

        boolean buy = args[1].equals("buy");
        int quantity;

        if (args[1].equals("sellall")) {
            ShopHelper.getServerUseTimesCache(item);
            quantity = placeholders.owned(player, item);

            if (quantity < 1) {
                return TradeResults.Result.failed("items");
            }
        } else if (buy || args[1].equals("sell")) {
            quantity = args.length == 5 ? validQuantity(args[4]) : 0;

            if (quantity < 1) {
                return TradeResults.Result.failed("quantity");
            }
        } else {
            return TradeResults.Result.failed("error");
        }

        ProductTradeStatus status;

        if (buy) {
            status = quantity == 1
                    ? BuyProductMethod.startBuy(item, player, true)
                    : BuyProductMethod.startBuy(item, player, true, false, quantity);
        } else {
            status = quantity == 1
                    ? SellProductMethod.startSell(item, player, true)
                    : SellProductMethod.startSell(item, player, true, false, false, quantity);
        }

        return TradeResults.of(buy, status);
    }

    /** 1~720의 정수만 거래한다. 그 밖은 0(거래 안 함). 값을 맞춰 주지 않는다. */
    static int validQuantity(String input) {
        try {
            int quantity = Integer.parseInt(input);
            return quantity >= 1 && quantity <= SelectedQuantities.MAX ? quantity : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
