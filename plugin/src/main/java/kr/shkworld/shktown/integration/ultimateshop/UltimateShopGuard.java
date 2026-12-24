package kr.shkworld.shktown.integration.ultimateshop;

import cn.superiormc.ultimateshop.api.ItemFinishTransactionEvent;
import cn.superiormc.ultimateshop.api.ItemPreTransactionEvent;
import cn.superiormc.ultimateshop.objects.buttons.ObjectItem;
import cn.superiormc.ultimateshop.objects.items.AbstractSingleThing;
import cn.superiormc.ultimateshop.objects.items.ThingType;
import kr.shkworld.shktown.core.market.MarketPermissions;
import kr.shkworld.shktown.core.market.MarketProtection;
import kr.shkworld.shktown.service.market.ShopBreaker;
import kr.shkworld.shktown.core.market.TradeMonitor;
import kr.shkworld.shktown.core.common.ServiceGate;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * UltimateShop 5.4.0 거래 보호 (market.md MARKET-DEC-001 B-2, 4.4 정적 분석). 모든 실제 거래는 자산 이동 전에
 * {@link ItemPreTransactionEvent}를 메인 스레드에서 거친다.
 * <ul>
 *   <li>① 사전(HIGHEST): 보호 비정상, Vault 경제 서비스 없음, 차단 중, 안전 종료 준비 중이면 취소. bypass 권한도 예외 없음.</li>
 *   <li>① 사전(HIGHEST): 가격 면제 권한을 가진 사람의 유료 구매는 그 거래만 취소한다. 그대로 두면 대금 없이 완료되어 ③이
 *       전체 상점을 멈춘다.</li>
 *   <li>사전(MONITOR): 취소가 되돌려졌으면 다시 취소하고 SEVERE. 아니면 잔액을 기록한다.</li>
 *   <li>③ 완료(MONITOR): 대금 방향이 기대와 다르면 차단기를 연다. <b>자산은 바꾸지 않는다.</b></li>
 *   <li>② 완료(MONITOR): 거래마다 즉시 {@code saveData} (ECONOMY-DEC-008). 성능 최적화는 측정 후 (AC-008).</li>
 * </ul>
 * 판정 중 예외는 차단 쪽으로 처리하고 리스너 밖으로 던지지 않는다 (DEC-002 (4)).
 */
public final class UltimateShopGuard implements Listener {
    private static final long NOTICE_INTERVAL_MILLIS = 3_000;
    /** UltimateShop이 이 권한을 가진 사람에게는 가격을 받지 않고 구매를 끝낸다 (HookManager.getPrice, 5.4.0 확인). */
    private static final String FREE_PURCHASE = "ultimateshop.bypassprice";

    private final JavaPlugin plugin;
    /** 사전 이벤트에서 연 장부 진행 표시 (완료 이벤트에서 기록). */
    private final java.util.Map<java.util.UUID, kr.shkworld.shktown.service.bank.LedgerHook.Ticket> tickets =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final ShopBreaker breaker;
    private final MarketProtection protection;
    private final TradeMonitor monitor = new TradeMonitor();
    private final Map<UUID, Long> lastNotice = new HashMap<>();
    private final ServiceGate gate;
    private final kr.shkworld.shktown.message.Messages messages;
    private volatile java.util.function.LongConsumer purchases = amount -> { };

    public UltimateShopGuard(JavaPlugin plugin, ShopBreaker breaker, MarketProtection protection, ServiceGate gate,
                             kr.shkworld.shktown.message.Messages messages) {
        this.plugin = plugin;
        this.gate = gate;
        this.messages = messages;
        this.breaker = breaker;
        this.protection = protection;
    }

    /** 잔액 감소가 확인된 재고 상점(shk-stock) 구매 금액을 받는다 (국고 주간 정산). */
    public void onStockPurchase(java.util.function.LongConsumer sink) {
        this.purchases = sink;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        if (!registered()) {
            throw new IllegalStateException("UltimateShop 거래 이벤트에 리스너가 등록되지 않았습니다.");
        }
    }

    /** 두 거래 이벤트 모두에 이 리스너가 걸려 있는가 (운영 중 상태 점검용). */
    public boolean registered() {
        return contains(ItemPreTransactionEvent.getHandlerList()) && contains(ItemFinishTransactionEvent.getHandlerList());
    }

    private boolean contains(HandlerList handlers) {
        for (var registered : handlers.getRegisteredListeners()) {
            if (registered.getListener() == this) {
                return true;
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void gate(ItemPreTransactionEvent event) {
        if (event.isCancelled()) {
            return;
        }
        try {
            var refusal = refusal();
            if (refusal != null) {
                event.setCancelled(true);
                notice(event.getPlayer(), refusal);
            } else if (free(event)) {
                event.setCancelled(true);
                notice(event.getPlayer(), text("market.refusal-free-price"));
            }
        } catch (RuntimeException | LinkageError e) {
            event.setCancelled(true);
            plugin.getLogger().log(Level.SEVERE, "상점 거래 사전 확인 오류: 거래를 취소했습니다.", e);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void recordBefore(ItemPreTransactionEvent event) {
        if (event.isCancelled()) {
            return;
        }
        var player = event.getPlayer();
        try {
            var refusal = refusal();
            if (refusal != null) {
                // HIGHEST에서 취소한 것을 다른 플러그인이 되돌렸다. 관례(MONITOR는 결과를 바꾸지 않음)보다 안전을 우선한다.
                event.setCancelled(true);
                plugin.getLogger().severe("상점 거래 취소가 다른 플러그인에 의해 해제되어 다시 취소했습니다: " + player.getUniqueId());
                notice(player, refusal);
                return;
            }
            if (free(event)) {
                event.setCancelled(true);
                plugin.getLogger().severe("가격 면제 권한자의 구매 취소가 다른 플러그인에 의해 해제되어 다시 취소했습니다: "
                        + player.getUniqueId());
                return;
            }
            monitor.before(player.getUniqueId(), key(event.getItem()), event.isBuyOrSell(), vaultMoney(event),
                    economy().getBalance(player));
            // 장부: 완료 이벤트에서 실제로 움직인 금액을 남긴다. 짝 없는 사전 기록은 다음 거래·퇴장 때 닫는다.
            var previous = tickets.put(player.getUniqueId(), kr.shkworld.shktown.service.bank.LedgerHook.of(plugin).begin(player.getUniqueId()));
            if (previous != null) {
                previous.abandon();
            }
        } catch (RuntimeException | LinkageError e) {
            event.setCancelled(true);
            plugin.getLogger().log(Level.SEVERE, "상점 거래 사전 판정 오류", e);
            trip("상점 거래 사전 판정 오류 (" + e + "): player=" + player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void checkAfter(ItemFinishTransactionEvent event) {
        var player = event.getPlayer();
        try {
            var economy = economy();
            if (economy == null) {
                trip("상점 거래 완료 판정 중 Vault 경제 서비스 없음: player=" + player.getUniqueId());
                return;
            }
            var verdict = monitor.after(player.getUniqueId(), key(event.getItem()), event.isBuyOrSell(),
                    economy.getBalance(player));
            var ticket = tickets.remove(player.getUniqueId());
            if (ticket != null) {
                if (verdict instanceof TradeMonitor.Ok ok) {
                    long moved = (long) Math.floor(ok.moved() + TradeMonitor.EPSILON);
                    ticket.record(event.isBuyOrSell() ? kr.shkworld.shktown.core.bank.LedgerKind.SHOP_BUY : kr.shkworld.shktown.core.bank.LedgerKind.SHOP_SELL,
                            java.math.BigDecimal.valueOf(event.isBuyOrSell() ? -moved : moved), null, key(event.getItem()));
                } else {
                    ticket.abandon();
                }
            }
            if (verdict instanceof TradeMonitor.Ok ok && event.isBuyOrSell()) {
                recordPurchase(event.getItem(), ok.moved());
            }
            if (verdict instanceof TradeMonitor.Anomaly anomaly) {
                trip(anomaly.detail() + " 수량=" + event.getAmount());
            } else if (verdict instanceof TradeMonitor.Unchecked unchecked && TradeMonitor.NO_PAIR.equals(unchecked.reason())) {
                // S9 L1: 판정하지 못한 거래를 운영에서 볼 수 있게 남긴다 (차단기는 열지 않음, MARKET-RISK-012).
                plugin.getLogger().warning("상점 거래 완료를 판정하지 못함 ("+ unchecked.reason() + "): player="
                        + player.getUniqueId() + ", item=" + key(event.getItem()) + ", 수량=" + event.getAmount());
            }
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.SEVERE, "상점 거래 완료 판정 오류", e);
            trip("상점 거래 완료 판정 오류 (" + e + "): player=" + player.getUniqueId());
        } finally {
            save(player);
        }
    }

    /** 기록 실패가 거래 판정(차단기)에 영향을 주지 않도록 예외를 여기서 끝낸다. */
    private void recordPurchase(ObjectItem item, double paid) {
        try {
            long amount = (long) Math.floor(paid + TradeMonitor.EPSILON);
            if (amount > 0 && item.getItemConfig().getConfigurationSection("shk-stock") != null) {
                purchases.accept(amount);
            }
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.SEVERE, "상점 구매액 전달 실패: " + key(item), e);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        monitor.forget(event.getPlayer().getUniqueId());
        lastNotice.remove(event.getPlayer().getUniqueId());
        var ticket = tickets.remove(event.getPlayer().getUniqueId());
        if (ticket != null) {
            ticket.abandon();
        }
    }

    /** 지금 거래를 시도하면 사전 확인을 통과하는가. */
    public boolean accepting() {
        return refusal() == null;
    }

    private String text(String key) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(messages.get(key));
    }

    private String refusal() {
        if (!protection.guarding()) {
            return text("market.refusal-unprotected");
        }
        if (economy() == null) {
            return text("market.refusal-no-economy");
        }
        if (!breaker.allowsTrades()) {
            return text("market.refusal-paused");
        }
        if (!gate.accepting()) {
            return gate.refusal();
        }
        return null;
    }

    private void trip(String detail) {
        var trip = breaker.tripDetected(detail);
        if (trip.isEmpty()) {
            return;
        }
        var logger = plugin.getLogger();
        logger.severe("상점 거래 이상 감지, 상점 거래를 차단합니다 (자동 환불·회수 없음): " + detail);
        for (var online : plugin.getServer().getOnlinePlayers()) {
            if (online.hasPermission(MarketPermissions.INSPECT)) {
                online.sendMessage("[SHK] 상점 거래 이상 감지로 상점을 차단했습니다. /shkmarket status");
            }
        }
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            try {
                breaker.sync();
            } catch (SQLException | RuntimeException e) {
                logger.log(Level.SEVERE, "상점 차단의 DB 기록 실패 (로컬 표식 유지, 1분마다 재시도)", e);
            }
        });
    }

    private void save(Player player) {
        try {
            player.saveData();
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "상점 거래 직후 플레이어 저장 실패: " + player.getUniqueId(), e);
        }
    }

    private void notice(Player player, String message) {
        long now = System.currentTimeMillis();
        var last = lastNotice.get(player.getUniqueId());
        if (last == null || now - last >= NOTICE_INTERVAL_MILLIS) {
            lastNotice.put(player.getUniqueId(), now);
            messages.show(player, "[SHK] " + message);
        }
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return registration == null ? null : registration.getProvider();
    }

    private static String key(ObjectItem item) {
        return item.getShop() + "/" + item.getProduct();
    }

    /** 돈을 받아야 하는데 UltimateShop이 받지 않을 구매인가. '*' 권한만 받은 운영진도 여기에 든다. */
    private static boolean free(ItemPreTransactionEvent event) {
        return event.isBuyOrSell() && event.getPlayer().hasPermission(FREE_PURCHASE) && vaultMoney(event);
    }

    /** 구매는 내는 가격(TakeResult), 판매는 받는 가격(GiveResult)에 양수의 Vault 화폐 항목이 있는가. */
    private static boolean vaultMoney(ItemPreTransactionEvent event) {
        Map<AbstractSingleThing, BigDecimal> prices;
        if (event.isBuyOrSell()) {
            prices = event.getTakeResult() == null ? null : event.getTakeResult().getResultMap();
        } else {
            prices = event.getGiveResult() == null ? null : event.getGiveResult().getResultMap();
        }
        if (prices == null) {
            return false;
        }
        for (var entry : prices.entrySet()) {
            var thing = entry.getKey();
            if (thing != null && thing.type == ThingType.HOOK_ECONOMY && thing.singleSection != null
                    && "Vault".equalsIgnoreCase(thing.singleSection.getString("economy-plugin"))
                    && entry.getValue() != null && entry.getValue().signum() > 0) {
                return true;
            }
        }
        return false;
    }
}
