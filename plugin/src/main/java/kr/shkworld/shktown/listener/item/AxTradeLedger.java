package kr.shkworld.shktown.listener.item;

import com.artillexstudios.axtrade.api.events.AxTradeCompleteEvent;
import com.artillexstudios.axtrade.trade.TradePlayer;
import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.service.bank.LedgerHook;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;

/**
 * AxTrade 플레이어 거래의 돈을 장부에 {@code TRADE}로 남긴다 (bank.md 3장, PM 2026-12-17). 거래가 확정된 뒤
 * ({@link AxTradeCompleteEvent}가 취소되지 않음) 양쪽이 넣은 Vault 금액을 읽어 각자의 순이동(받은 돈 − 준 돈)을 기록한다.
 *
 * <p>실제 잔액 이동은 이벤트 뒤에 AxTrade가 한다. 그래서 진행 표시를 바로 열고, 잠시 뒤 기록하면서 닫는다. 그 사이에는
 * 기타 입출금 감지가 건너뛴다. AxTrade가 이동에 실패하면 장부와 잔액이 어긋나고, 다음 감지가 기타 입출금으로 맞춘다.
 */
public final class AxTradeLedger implements Listener {
    /** AxTrade의 Vault 통화 훅 클래스 이름 (1.28.2 확인). 다른 통화(포인트 등)는 돈이 아니므로 기록하지 않는다. */
    static final String VAULT_HOOK = "com.artillexstudios.axtrade.hooks.currency.VaultHook";
    private static final long RECORD_DELAY_TICKS = 40L;

    private final JavaPlugin plugin;

    private AxTradeLedger(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public static void register(JavaPlugin plugin) {
        plugin.getServer().getPluginManager().registerEvents(new AxTradeLedger(plugin), plugin);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onComplete(AxTradeCompleteEvent event) {
        try {
            var trade = event.getTrade();
            var first = trade.getPlayer1();
            var second = trade.getPlayer2();
            long firstGave = vault(first);
            long secondGave = vault(second);
            if (firstGave == 0 && secondGave == 0) {
                return;
            }
            record(first, secondGave - firstGave, second.getPlayer().getName());
            record(second, firstGave - secondGave, first.getPlayer().getName());
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().warning("AxTrade 거래 장부 기록 실패 (돈에는 영향 없음, 기타 입출금으로 잡힘): " + e);
        }
    }

    private void record(TradePlayer side, long net, String counterpart) {
        if (net == 0) {
            return;
        }
        var ticket = LedgerHook.of(plugin).begin(side.getPlayer().getUniqueId());
        plugin.getServer().getScheduler().runTaskLater(plugin,
                () -> ticket.record(LedgerKind.TRADE, BigDecimal.valueOf(net), counterpart, null), RECORD_DELAY_TICKS);
    }

    /** 거래에 넣은 Vault 돈 (원 미만 버림). */
    private static long vault(TradePlayer side) {
        double total = 0;
        for (var entry : side.getCurrencies().entrySet()) {
            if (entry.getKey().getClass().getName().equals(VAULT_HOOK) && entry.getValue() != null) {
                total += entry.getValue();
            }
        }
        return (long) Math.floor(total + 0.005);
    }
}
