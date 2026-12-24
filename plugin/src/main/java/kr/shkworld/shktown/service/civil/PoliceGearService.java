package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.PoliceGear;
import kr.shkworld.shktown.core.civil.PoliceGear.Viewer;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.util.HashSet;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 경찰 장비 구매 (CIVIL-REQ-023, {@code /경찰장비 구매 <장비 ID>}). 경찰청장이 사고 값은 경찰 공금에서 나간다(적자 허용).
 * 판정은 {@link PoliceGear}, 여기서는 공금 출금·지급·기록을 한다.
 *
 * <ul>
 *   <li>서버 종료 준비(드레인) 중이면 다른 돈 경로처럼 새 구매를 받지 않는다 ({@link ServiceGate}).</li>
 *   <li>순서: 거절 판정 → 아이템 생성·인벤토리 공간 확인 → 공금 출금(장부 기록) → 지급. 출금 전에 거절하면 공금은 그대로다.</li>
 *   <li>출금이 끝났을 때 청장이 접속을 끊었으면 아이템을 줄 수 없으므로 같은 금액을 공금에 되돌린다.</li>
 *   <li>공간 확인 뒤 그 사이 인벤토리가 찼다면 넘친 만큼만 발밑에 떨어뜨린다 ({@link CustomItems#give}).</li>
 *   <li>메뉴의 공금 값은 메인 스레드 캐시다: {@code fund-refresh-seconds}마다 DB에서 다시 읽고, 구매하면 바로 바뀐다.</li>
 * </ul>
 */
public final class PoliceGearService {
    /** 공금 읽기 작업의 줄 (플레이어 작업과 섞이지 않는다). */
    private static final UUID FUND_READER = new UUID(0L, 0x9EA2L);

    private final JavaPlugin plugin;
    private final CivilService civil;
    private final String agency;
    private final String fundAccount;
    private final TreasuryStorage treasury;
    private final DeficitAlerts alerts;
    private final PlayerTasks tasks;
    private final Messages messages;
    private volatile PoliceGear.Config config;
    private final ServiceGate gate;
    private final Set<UUID> buying = new HashSet<>();
    private volatile OptionalLong fund = OptionalLong.empty();

    public PoliceGearService(JavaPlugin plugin, CivilService civil, String agency, String fundAccount,
                             TreasuryStorage treasury, DeficitAlerts alerts, PlayerTasks tasks, Messages messages,
                             PoliceGear.Config config, ServiceGate gate) {
        this.plugin = plugin;
        this.civil = civil;
        this.agency = agency;
        this.fundAccount = fundAccount;
        this.treasury = treasury;
        this.alerts = alerts;
        this.tasks = tasks;
        this.messages = messages;
        this.config = config;
        this.gate = gate;
    }

    public void enable() {
        long period = config.fundRefreshSeconds() * 20L;
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::refreshFund, 1L, period);
    }

    /** 장비 목록·가격을 바꾼다. 처리 중인 구매는 시작할 때 값으로 끝난다. 공금 표시 갱신 주기는 켤 때 값이다. */
    public void reload(PoliceGear.Config next) {
        config = next;
    }

    public PoliceGear.Config config() {
        return config;
    }

    public OptionalLong fund() {
        return fund;
    }

    /** 경찰청장이면 CHIEF, 경찰청 소속이면 MEMBER. 메인 스레드에서 부른다. */
    public Viewer viewer(OfflinePlayer player) {
        var session = civil.session(player.getUniqueId()).orElse(null);
        if (session == null || !session.agency().id().equals(agency)) {
            return Viewer.NONE;
        }
        return session.head() ? Viewer.CHIEF : Viewer.MEMBER;
    }

    private void refreshFund() {
        if (tasks.busy(FUND_READER)) {
            return;
        }
        tasks.run(FUND_READER, c -> treasury.find(c, fundAccount), account -> account.ifPresent(
                found -> fund = OptionalLong.of(found.balance())), () -> {});
    }

    /** {@code /경찰장비 구매 <id>}. 결과는 플레이어에게 바로 알린다. */
    public void buy(Player player, String id) {
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        var result = PoliceGear.check(config, id, viewer(player));
        if (!result.ok()) {
            refuse(player, result.refusal(), result.item());
            return;
        }
        var gear = result.item();
        if (!buying.add(player.getUniqueId())) {
            messages.send(player, "police-gear.busy");
            return;
        }
        ItemStack[] stacks;
        try {
            stacks = gear.items().stream().map(item -> CustomItems.create(item, gear.amount())).toArray(ItemStack[]::new);
        } catch (RuntimeException e) {
            buying.remove(player.getUniqueId());
            plugin.getLogger().warning("[경찰 장비] 아이템을 만들지 못했습니다 (CraftEngine 정의 확인): " + gear.id() + " -> "
                    + gear.items());
            refuse(player, PoliceGear.Refusal.NOT_READY, gear);
            return;
        }
        if (!CustomItems.canReceive(player, stacks)) {
            buying.remove(player.getUniqueId());
            messages.send(player, "police-gear.no-space");
            return;
        }
        long price = gear.price().getAsLong();
        var buyer = player.getUniqueId();
        var ref = "police-gear:" + UUID.randomUUID();
        var note = gear.name() + " " + gear.total() + "개, 구매 " + player.getName() + " (" + buyer + ")";
        plugin.getLogger().info("[경찰 장비] 구매 처리 시작: " + ref + ", " + note + ", " + price + "원");
        tasks.run(buyer, connection -> JdbcTransaction.run(connection, c -> {
            var out = treasury.withdraw(c, fundAccount, price, Kind.WITHDRAW, ref, "police-gear", note,
                    System.currentTimeMillis());
            if (!out.applied()) {
                throw new SQLException("경찰 공금 출금이 반영되지 않았습니다: " + out.outcome());
            }
            return out;
        }), out -> {
            buying.remove(buyer);
            fund = OptionalLong.of(out.balanceAfter());
            alerts.changed(fundAccount, out.balanceAfter(), -price);
            var online = plugin.getServer().getPlayer(buyer);
            if (online == null) {
                refund(ref, price, note);
                return;
            }
            int dropped = 0;
            try {
                for (var stack : stacks) {
                    dropped += CustomItems.give(online, stack);
                }
            } catch (RuntimeException e) {
                // 출금·장부는 반영됐다: 지급 여부를 확인해 수동 보정한다
                plugin.getLogger().log(Level.SEVERE, "[경찰 장비] 공금은 나갔는데 지급 중 오류, 수동 확인 필요: " + ref + ", "
                        + note + ", " + price + "원", e);
                messages.tellPayment(online, ref, "police-gear.give-failed");
                return;
            }
            plugin.getLogger().info("[경찰 장비] 구매: " + ref + ", " + note + ", " + price + "원, 남은 공금 "
                    + out.balanceAfter() + (dropped > 0 ? ", 발밑 " + dropped + "개" : ""));
            messages.send(online, "police-gear.bought", "name", gear.name(), "amount", gear.total(),
                    "price", PoliceGear.grouped(price), "fund", PoliceGear.grouped(out.balanceAfter()));
            if (dropped > 0) {
                messages.send(online, "police-gear.dropped", "count", dropped);
            }
        }, () -> {
            buying.remove(buyer);
            plugin.getLogger().warning("[경찰 장비] 공금 출금 실패(공금은 그대로): " + ref + ", " + note);
            var online = plugin.getServer().getPlayer(buyer);
            if (online != null) {
                messages.send(online, "police-gear.failed");
            }
        });
    }

    /** 출금 뒤 아이템을 줄 수 없었다 (청장이 나갔다): 같은 금액을 공금에 되돌린다. */
    private void refund(String ref, long price, String note) {
        tasks.run(FUND_READER, connection -> JdbcTransaction.run(connection, c -> treasury.deposit(c, fundAccount, price,
                Kind.DEPOSIT, ref + ":refund", "police-gear", "장비 미지급 반환: " + note, System.currentTimeMillis())),
                out -> {
                    switch (out.outcome()) {
                        case APPLIED -> {
                            fund = OptionalLong.of(out.balanceAfter());
                            plugin.getLogger().warning("[경찰 장비] 청장이 나가 지급하지 못해 공금에 되돌림: " + ref + ", " + price + "원");
                        }
                        case DUPLICATE -> plugin.getLogger().warning("[경찰 장비] 이미 되돌린 구매: " + ref);
                        default -> plugin.getLogger().severe("[경찰 장비] 지급하지 못한 구매를 공금에 되돌리지 못함("
                                + out.outcome() + "), 수동 보정 필요: " + ref + ", " + note + ", " + price + "원");
                    }
                },
                () -> plugin.getLogger().severe("[경찰 장비] 지급하지 못한 구매의 공금 반환 실패, 수동 보정 필요: " + ref + ", "
                        + note + ", " + price + "원"));
    }

    private void refuse(Player player, PoliceGear.Refusal refusal, PoliceGear.Item item) {
        messages.send(player, "police-gear.refused." + refusal.key(), "name", item == null ? "" : item.name());
    }
}
