package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules;
import kr.shkworld.shktown.listener.living.PlayerStatusEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.living.SlaughterStorage;
import kr.shkworld.shktown.service.economy.ItemPurchaseService;
import kr.shkworld.shktown.service.economy.ItemPurchases;
import kr.shkworld.shktown.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;

/**
 * 도축 입장권 구매 ({@code /도축장 입장권구매 <기본|추가> [수량]}, slaughter.md 5장).
 * 일일 구매량 기록 → 영수증 결제(S13) → 입장권 아이템 지급 순서이고, 결제가 안 되면 기록을 되돌린다.
 */
final class SlaughterTicketSales {
    /** 추가 입장권 한 번의 최대 구매 수량 (오타 방지). */
    static final int MAX_EXTRA = 64;

    private final JavaPlugin plugin;
    private final SlaughterRules rules;
    private final SlaughterStorage storage;
    private final PlayerTasks tasks;
    private final Messages messages;
    /** 영수증 결제를 쓸 수 없으면 null (판매하지 않는다, POL-087). */
    private ItemPurchases purchases;
    private String currency = "";

    SlaughterTicketSales(JavaPlugin plugin, SlaughterRules rules, SlaughterStorage storage, PlayerTasks tasks,
                         Messages messages) {
        this.plugin = plugin;
        this.rules = rules;
        this.storage = storage;
        this.tasks = tasks;
        this.messages = messages;
    }

    void purchases(ItemPurchases purchases, String currency) {
        this.purchases = purchases;
        this.currency = currency;
    }

    void buy(Player player, String kind, String amountText) {
        boolean basic;
        if (kind.equals("기본")) {
            basic = true;
        } else if (kind.equals("추가")) {
            basic = false;
        } else {
            player.sendMessage(messages.get("living.slaughter.usage"));
            return;
        }
        int amount;
        try {
            amount = Integer.parseInt(amountText);
        } catch (NumberFormatException error) {
            amount = 0;
        }
        int max = basic ? rules.tickets().basicDaily() : MAX_EXTRA;
        if (amount < 1 || amount > max) {
            player.sendMessage(messages.get("living.slaughter.ticket-amount", "max", max));
            return;
        }
        if (!SlaughterTickets.hasRoom(player, amount)) {
            player.sendMessage(messages.get("living.slaughter.ticket-no-space"));
            return;
        }
        long price = (long) amount * (basic ? rules.tickets().basicPrice() : rules.tickets().extraPrice());
        Economy economy;
        try {
            economy = economy();
        } catch (IllegalStateException error) {
            player.sendMessage(error.getMessage());
            return;
        }
        if (!economy.has(player, price)) {
            player.sendMessage(messages.get("living.slaughter.ticket-no-money", "price", price));
            return;
        }
        // POL-087 (D-021 A): 영수증 결제를 쓸 수 없으면 기록 없는 직접 출금으로 팔지 않는다 (일일 구매 기록 전에 거절).
        if (!ItemPurchases.usable(purchases)) {
            player.sendMessage(messages.get("common.purchase-unavailable"));
            return;
        }
        var id = player.getUniqueId();
        long day = TimeSettings.slaughterPeriod(java.time.Instant.now(), rules.zone());
        int count = amount;
        // ① 일일 구매량을 먼저 기록하고 ② 같은 틱에 출금 후 입장권 아이템을 지급, 출금 실패 시 ③ 기록을 되돌린다.
        // 기록부터 지급·되돌림까지 메뉴는 구매 전 상태를 유지하고 끝나면 바로 다시 읽는다 (D2·D5). END는 모든 끝에서 한 번.
        Runnable finished = () -> plugin.getServer().getPluginManager().callEvent(
                new PlayerStatusEvent(id,
                        PlayerStatusEvent.Phase.END));
        plugin.getServer().getPluginManager().callEvent(new PlayerStatusEvent(id,
                PlayerStatusEvent.Phase.BEGIN));
        tasks.run(player, connection -> storage.recordPurchase(connection, id, count, basic, day,
                rules.tickets().basicDaily()), granted -> {
            if (!granted) {
                finished.run();
                player.sendMessage(messages.get("living.slaughter.ticket-daily-limit", "limit", rules.tickets().basicDaily(),
                        "period", TimeSettings.slaughter().lengthText(),
                        "reset", TimeSettings.slaughter().resetText(java.time.Instant.now(), rules.zone())));
                return;
            }
            Runnable release = () -> tasks.run(id, connection -> {
                storage.releasePurchase(connection, id, count, basic, day);
                return null;
            }, ignored -> finished.run(), () -> {
                finished.run();
                plugin.getLogger().severe("도축 입장권 구매 기록 되돌리기 실패 (오늘 구매 한도가 더 소모됨): player=" + id
                        + ", amount=" + count + ", basic=" + basic);
            });
            // S13: 영수증 결제 + 작업 기록. 보류·기록 실패는 돈이 빠졌을 수 있으므로 일일 구매 기록을 되돌리지 않는다.
            if (!player.isOnline() || !SlaughterTickets.hasRoom(player, count)) {
                player.sendMessage(messages.get("living.slaughter.ticket-no-space"));
                release.run();
                return;
            }
            var request = new ItemPurchaseService.Request(id,
                    "ticket:" + (basic ? "basic" : "extra"), "shktown:slaughter_ticket", count,
                    BigDecimal.valueOf(price), currency);
            purchases.buy(player, request, () -> {
                int overflow = SlaughterTickets.give(player, count);
                if (overflow > 0) {
                    plugin.getLogger().warning("도축 입장권 지급 중 공간 부족 (초과분 드롭): player=" + id + ", dropped=" + overflow);
                }
                player.saveData();
            }, outcome -> {
                switch (outcome) {
                    case CONFIRMED -> {
                        finished.run();
                        player.sendMessage(messages.get("living.slaughter.ticket-bought", "amount", count, "price", price));
                    }
                    case CANCELLED, UNAVAILABLE -> {
                        player.sendMessage(messages.get("living.slaughter.ticket-no-money", "price", price));
                        release.run();
                    }
                    case DUPLICATE -> {
                        player.sendMessage(messages.get("common.busy"));
                        release.run();
                    }
                    case HELD -> {
                        finished.run();
                        player.sendMessage(messages.get("common.purchase-held"));
                    }
                    case RECORD_FAILED -> {
                        finished.run();
                        player.sendMessage(messages.get("common.purchase-record-failed"));
                    }
                }
            });
        }, () -> {
            finished.run();
            player.sendMessage(messages.get("living.slaughter.unavailable"));
        });
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            throw new IllegalStateException("Vault 경제 시스템에 연결되어 있지 않습니다.");
        }
        return registration.getProvider();
    }
}
