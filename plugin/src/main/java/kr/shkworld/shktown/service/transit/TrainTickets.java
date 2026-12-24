package kr.shkworld.shktown.service.transit;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Supplier;
import kr.shkworld.shktown.core.transit.TrainLine;
import kr.shkworld.shktown.core.transit.TrainMenu;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.core.transit.TripPolicy;
import kr.shkworld.shktown.core.transit.TripRecord;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.service.economy.ItemPurchaseService;
import kr.shkworld.shktown.service.economy.ItemPurchases;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 기차표 판매 (TRANSIT-REQ-093). 판매원 가까이에서 원하는 만큼 산다. 국고 귀속은 판 때 한 번뿐이고 표를 쓰거나 돌려받아도 바뀌지 않는다.
 *
 * <p>화면이 고른 수량은 콘솔 명령 {@code shktransitqty <플레이어> <수량>}으로 받아 합계를 보여 준다.
 */
public final class TrainTickets implements CommandExecutor, Listener {
    public static final String TX_TYPE = "TRANSIT_TICKET";
    public static final String QUANTITY_COMMAND = "shktransitqty";
    /** 가방을 모두 표로 채우는 수. 한 번에 이보다 많이 받을 수 없다. */
    static final int MOST = 360;

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final TripPayments payments;
    private final ItemPurchases purchases;
    private final TripFareService fares;
    private final String currency;
    private final PlayEvents events;
    private final Map<UUID, Integer> quantities = new HashMap<>();

    public TrainTickets(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config, TripPayments payments,
                        ItemPurchases purchases, TripFareService fares, String currency, PlayEvents events) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.payments = payments;
        this.purchases = purchases;
        this.fares = fares;
        this.currency = currency;
        this.events = events;
    }

    TrainMenu.Tickets view(Player player) {
        var line = config.get().train();
        return new TrainMenu.Tickets(line.ticket().price(), quantities.getOrDefault(player.getUniqueId(), 1),
                CustomItems.count(player, line.ticket().item()), fares.balance(player.getUniqueId(), currency),
                open(line) && seller(line, player).isPresent());
    }

    private boolean open(TrainLine line) {
        return line.open() && payments.available() && ItemPurchases.usable(purchases);
    }

    private static Optional<TrainLine.End> seller(TrainLine line, Player player) {
        var at = player.getLocation();
        return line.sellerNear(at.getWorld().getName(), at.getX(), at.getY(), at.getZ());
    }

    public void buy(Player player, String amountText) {
        int amount = amount(amountText);
        if (amount == 0) {
            messages.send(player, "transit-use.train.ticket-amount", "most", String.valueOf(MOST));
            return;
        }
        var line = config.get().train();
        var seller = seller(line, player);
        if (seller.isEmpty()) {
            messages.send(player, "transit-use.train.no-seller");
            return;
        }
        if (!open(line)) {
            messages.send(player, "transit-use.train.ticket-closed");
            return;
        }
        long price = line.ticket().price() * amount;
        if (TripPolicy.fundsCheck(price, fares.balance(player.getUniqueId(), currency)).isPresent()) {
            messages.send(player, "transit-use.train.ticket-no-money", "price", String.format("%,d", price));
            return;
        }
        ItemStack tickets;
        try {
            tickets = CustomItems.create(line.ticket().item(), amount);
        } catch (IllegalStateException e) {
            plugin.getLogger().severe("[교통] 기차표 아이템을 만들 수 없어 팔지 못합니다: " + e.getMessage());
            messages.send(player, "transit-use.train.ticket-closed");
            return;
        }
        if (!CustomItems.canReceive(player, tickets)) {
            messages.send(player, "transit-use.train.ticket-no-space");
            return;
        }
        var name = player.getName();
        var request = new ItemPurchaseService.Request(player.getUniqueId(), "train-ticket", line.ticket().item(), amount,
                BigDecimal.valueOf(price), currency);
        purchases.buy(player, request, () -> {
            int dropped = CustomItems.give(player, tickets);
            if (dropped > 0) {
                plugin.getLogger().warning("[교통] 기차표를 받을 자리가 부족해 발밑에 떨어뜨렸습니다: " + name + " " + dropped + "장");
            }
            player.saveData();
        }, new Sale(player.getUniqueId(), name, seller.get().id(), amount, price), (outcome, txId) -> sold(player, outcome, txId, amount, price));
    }

    private void sold(Player player, ItemPurchases.Outcome outcome, UUID txId, int amount, long price) {
        switch (outcome) {
            case CONFIRMED -> {
                messages.send(player, "transit-use.train.ticket-bought", "amount", String.valueOf(amount),
                        "price", String.format("%,d", price));
                events.record(player, "transit_ticket", String.valueOf(amount));
            }
            case CANCELLED -> messages.send(player, "transit-use.train.ticket-no-money", "price", String.format("%,d", price));
            case UNAVAILABLE -> messages.send(player, "transit.unavailable");
            case DUPLICATE -> messages.send(player, "common.busy");
            case HELD -> messages.tellPayment(player, txId, "common.purchase-held");
            case RECORD_FAILED -> messages.tellPayment(player, txId, "common.purchase-record-failed");
        }
    }

    /** 판매를 이용 기록에도 남긴다. 거래가 확정되는 트랜잭션에서 같은 번호로 쓴다. */
    private final class Sale implements ItemPurchaseService.Grant {
        private final UUID player;
        private final String name;
        private final String station;
        private final int amount;
        private final long price;

        Sale(UUID player, String name, String station, int amount, long price) {
            this.player = player;
            this.name = name;
            this.station = station;
            this.amount = amount;
            this.price = price;
        }

        @Override
        public void grant(Connection connection) {
        }

        @Override
        public void grant(Connection connection, UUID txId, long treasury) throws SQLException {
            long now = System.currentTimeMillis();
            payments.record(connection, new TripRecord(txId, TripRecord.Kind.TICKET, player, name, "", station, "", "", 0, amount,
                    price, 0, treasury, TripRecord.State.COMPLETED, "bought", now, OptionalLong.empty(), OptionalLong.of(now)));
        }
    }

    /** @return 살 수 있는 수가 아니면 0 */
    static int amount(String text) {
        try {
            int amount = Integer.parseInt(text);
            return amount >= 1 && amount <= MOST ? amount : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        var player = sender instanceof ConsoleCommandSender && args.length == 2 ? plugin.getServer().getPlayerExact(args[0]) : null;
        if (player != null) {
            quantities.put(player.getUniqueId(), Math.max(1, amount(args[1])));
        }
        return true;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        quantities.remove(event.getPlayer().getUniqueId());
    }
}
