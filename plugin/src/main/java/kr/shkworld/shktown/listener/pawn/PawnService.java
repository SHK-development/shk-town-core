package kr.shkworld.shktown.listener.pawn;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.pawn.PawnBoard;
import kr.shkworld.shktown.core.pawn.PawnCounter;
import kr.shkworld.shktown.core.pawn.PawnDesk;
import kr.shkworld.shktown.core.pawn.PawnDesk.Result;
import kr.shkworld.shktown.core.pawn.PawnRules;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.pawn.PawnExchangeStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/**
 * 전당포 창구의 서버 쪽 실행: 상자 화면({@link Pawnshop})과 {@code /전당포} 명령({@link PawnCommand})이 같은 한 길을 쓴다.
 * 판매·교환 판정과 순서는 {@link PawnCounter}·{@link PawnDesk}, 여기서는 Bukkit 가방·Vault 입금·장부·교환 기록 저장·채팅 안내를 맡는다.
 *
 * <p>모든 거래는 메인 스레드에서 한 번에 끝난다: 입금 → 회수, 회수 실패 시 입금 되돌림 ({@link PawnDesk}). 지급 재원(발행)은
 * {@link #pay} 한 곳에서 Vault 입금으로 한다. 현금다발을 교환하면 고유 ID를 DB에 기록해 재기동 뒤에도 복제품을 거절한다.
 */
public final class PawnService {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final ServiceGate gate;
    private boolean enabled;
    private final PawnDesk desk;
    private final PawnCounter counter;
    private final NamespacedKey principalKey;
    private final NamespacedKey bundleKey;
    /** CraftEngine에 없는 아이템 (아이템 로드 뒤 채운다, 메인 스레드). */
    private final Set<String> missing = new HashSet<>();
    private final PawnExchangeStorage exchanges = new PawnExchangeStorage();
    private PlayerTasks tasks;
    private volatile boolean exchangesLoaded;

    public PawnService(JavaPlugin plugin, Messages messages, ServiceGate gate, boolean enabled, PawnRules rules) {
        this.plugin = plugin;
        this.messages = messages;
        this.gate = gate;
        this.enabled = enabled;
        this.desk = new PawnDesk(rules);
        this.counter = new PawnCounter(desk, this::status, this::exchangeReady, item -> !missing.contains(item));
        this.principalKey = new NamespacedKey(plugin, "pawn_principal");
        this.bundleKey = new NamespacedKey(plugin, "pawn_bundle_id");
    }

    public PawnDesk desk() {
        return desk;
    }

    /** 거래를 받을지 바꾼다 (config.yml pawnshop.enabled). */
    void enabled(boolean enabled) {
        this.enabled = enabled;
    }

    public PawnRules rules() {
        return desk.rules();
    }

    public Set<String> missing() {
        return missing;
    }

    /** 거래를 받는 상태: 설정 꺼짐 / 안전 종료 중 / 열림. */
    public PawnCounter.Status status() {
        if (!enabled) {
            return PawnCounter.Status.DISABLED;
        }
        return gate.accepting() ? PawnCounter.Status.OPEN : PawnCounter.Status.DRAINING;
    }

    private boolean exchangeReady() {
        return tasks != null && exchangesLoaded;
    }

    /**
     * 교환 기록 테이블을 준비하고 기동 때 읽는다. 읽기 전·실패 시에는 교환(뒷거래)만 막는다.
     *
     * @return DB 작업 실행기 (database가 없거나 준비에 실패하면 null, 대리 감정·구매도 쓰지 못한다)
     */
    PlayerTasks load(DataSource database) {
        if (database == null) {
            plugin.getLogger().warning("[전당포] database 설정이 없어 뒷거래(현금다발 교환)·대리 감정·구매를 막습니다.");
            return null;
        }
        try {
            exchanges.initialize(database);
            tasks = new PlayerTasks(plugin, database);
            tasks.run(new UUID(0, 0), exchanges::all, loaded -> {
                desk.markExchanged(loaded);
                exchangesLoaded = true;
                plugin.getLogger().info("[전당포] 교환 기록 " + loaded.size() + "건을 읽었습니다.");
            }, () -> plugin.getLogger().severe("[전당포] 교환 기록을 읽지 못해 뒷거래를 막습니다."));
        } catch (java.io.IOException | java.sql.SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "[전당포] 교환 기록 테이블을 준비하지 못해 뒷거래를 막습니다.", e);
        }
        return tasks;
    }

    // ---------------------------------------------------------------- 결과 안내

    /** 거래를 받지 않는 상태면 이유를 알리고 true. */
    boolean refuseIfClosed(Player player) {
        switch (status()) {
            case DISABLED -> messages.send(player, "pawnshop.disabled");
            case DRAINING -> messages.show(player, gate.refusal());
            case OPEN -> {
                return false;
            }
        }
        return true;
    }

    private void refused(Player player, Result.Refused reason) {
        switch (reason) {
            case DISABLED -> messages.send(player, "pawnshop.disabled");
            case DRAINING -> messages.show(player, gate.refusal());
            case UNAVAILABLE -> messages.send(player, "pawnshop.cash-unavailable");
            default -> messages.send(player, "pawnshop.refused-"
                    + reason.name().toLowerCase(Locale.ROOT).replace('_', '-'));
        }
    }

    // ---------------------------------------------------------------- 거래

    /** 단일 지급 경로: 발행(Vault 입금, 개발자 답변 15). 입금은 반환 시점에 MeowEco DB에 커밋된다. */
    private PawnDesk.Payout pay(Player player, String what) {
        return new PawnDesk.Payout() {
            @Override
            public boolean pay(long amount) {
                var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
                if (registration == null) {
                    return false;
                }
                var ticket = kr.shkworld.shktown.service.bank.LedgerHook.of(plugin).begin(player.getUniqueId());
                net.milkbowl.vault.economy.EconomyResponse response;
                try {
                    response = registration.getProvider().depositPlayer(player, amount);
                } catch (RuntimeException e) {
                    ticket.abandon();
                    throw e;
                }
                if (!response.transactionSuccess()) {
                    ticket.abandon();
                    plugin.getLogger().warning("[전당포] 지급 실패(회수하지 않음): player=" + player.getUniqueId() + ", " + what
                            + ", amount=" + amount + ", " + response.errorMessage);
                    return false;
                }
                ticket.record(kr.shkworld.shktown.core.bank.LedgerKind.PAWN_SELL, java.math.BigDecimal.valueOf(amount), null, what);
                return true;
            }

            @Override
            public void refund(long amount) {
                var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
                boolean reverted = registration != null && kr.shkworld.shktown.service.bank.LedgerHook.of(plugin).move(player.getUniqueId(),
                        kr.shkworld.shktown.core.bank.LedgerKind.PAWN_SELL, -amount, null, what + " 취소",
                        () -> registration.getProvider().withdrawPlayer(player, amount).transactionSuccess());
                if (!reverted) {
                    plugin.getLogger().severe("[전당포] 회수 실패 뒤 지급 되돌리기 실패(수동 확인 필요): player="
                            + player.getUniqueId() + ", " + what + ", amount=" + amount);
                } else {
                    plugin.getLogger().warning("[전당포] 회수 실패로 지급을 되돌림: player=" + player.getUniqueId() + ", " + what);
                }
            }
        };
    }

    private PawnDesk.Holdings holdings(Player player) {
        return new PawnDesk.Holdings() {
            @Override
            public int count(String item) {
                return CustomItems.count(player, item);
            }

            @Override
            public boolean take(String item, int amount) {
                if (CustomItems.count(player, item) < amount) {
                    return false;
                }
                CustomItems.take(player, new HashMap<>(Map.of(item, amount)));
                player.saveData();
                return true;
            }
        };
    }

    /**
     * 정상 도난품 판매. 결과(성공·거절)는 채팅으로 알린다.
     *
     * @param item 전체 아이템 ID
     * @param all  true면 가진 만큼 모두, false면 1개
     * @return 팔았는가
     */
    boolean sell(Player player, String item, boolean all) {
        int amount = all ? CustomItems.count(player, item) : 1;
        var result = counter.sell(holdings(player), pay(player, "sell " + item), item, Math.max(1, amount));
        if (result instanceof Result.Sold sold) {
            plugin.getLogger().info("[전당포] 판매: player=" + player.getUniqueId() + ", item=" + item + ", count="
                    + sold.amount() + ", paid=" + sold.total());
            messages.send(player, "pawnshop.sold", "item", CustomItems.displayName(item), "count", sold.amount(),
                    "paid", Won.format(sold.total()));
            return true;
        }
        refused(player, (Result.Refused) result);
        return false;
    }

    /**
     * 현금다발 교환 (뒷거래). 다발은 고유 ID로만 고른다: 지금 이 플레이어의 가방에 있는 그 ID의 다발을 다시 찾아, 종류·원금을
     * 아이템에 기록된 값으로 읽는다. 없는 ID·남의 ID·이미 교환한 ID는 아무것도 바꾸지 않는다. 결과는 채팅으로 알린다.
     *
     * @return 교환했는가
     */
    boolean exchange(Player player, String bundleId) {
        var kind = new String[]{"unknown"};
        PawnCounter.Bundles found = id -> bundles(player).find(id).map(bundle -> {
            kind[0] = bundle.kind();
            return bundle;
        });
        var result = counter.exchange(found, pay(player, "cash " + bundleId), bundleId);
        if (result instanceof Result.Exchanged done) {
            plugin.getLogger().info("[전당포] 뒷거래: player=" + player.getUniqueId() + ", bundle=" + bundleId
                    + ", principal=" + done.principal() + ", paid=" + done.paid());
            messages.send(player, "pawnshop.exchanged", "principal", Won.format(done.principal()),
                    "fee", Won.format(done.fee()), "paid", Won.format(done.paid()));
            record(player.getUniqueId(), bundleId, kind[0], done);
            return true;
        }
        var refusal = (Result.Refused) result;
        if (refusal == Result.Refused.ALREADY_EXCHANGED || refusal == Result.Refused.UNKNOWN_PRINCIPAL) {
            plugin.getLogger().warning("[전당포] 교환 거절(" + refusal + "): player=" + player.getUniqueId() + ", bundle=" + bundleId);
        }
        refused(player, refusal);
        return false;
    }

    /** 교환 기록 저장 (비동기). 저장 전에 크래시가 나도 아이템은 이미 회수됐고, 남는 위험은 그 사이 복제품 교환뿐이다. */
    private void record(UUID playerId, String bundleId, String kind, Result.Exchanged done) {
        long at = System.currentTimeMillis();
        tasks.run(playerId, connection -> exchanges.record(connection, bundleId, playerId, kind,
                        done.principal(), done.paid(), at),
                inserted -> {
                    if (!inserted) {
                        plugin.getLogger().warning("[전당포] 이미 기록된 현금다발이 교환됨(복제 의심): player=" + playerId
                                + ", bundle=" + bundleId);
                    }
                },
                () -> plugin.getLogger().severe("[전당포] 교환 기록 저장 실패(재기동 뒤 복제품 거절 불가): bundle=" + bundleId));
    }

    private PawnCounter.Bundles bundles(Player player) {
        return bundleId -> {
            var inventory = player.getInventory();
            var contents = inventory.getStorageContents();
            for (int slot = 0; slot < contents.length; slot++) {
                var stack = contents[slot];
                var kind = CustomItems.id(stack);
                if (!desk.rules().cash().containsKey(kind)) {
                    continue;
                }
                var data = stack.getItemMeta().getPersistentDataContainer();
                if (!bundleId.equals(data.get(bundleKey, PersistentDataType.STRING))) {
                    continue;
                }
                Long principal = data.get(principalKey, PersistentDataType.LONG);
                if (principal == null) {
                    continue;
                }
                return Optional.of(new PawnCounter.Found(kind, principal, bundleAt(player, slot, stack)));
            }
            return Optional.empty();
        };
    }

    private PawnDesk.Bundle bundleAt(Player player, int slot, ItemStack stack) {
        var inventory = player.getInventory();
        var single = stack.clone();
        single.setAmount(1);
        return new PawnDesk.Bundle() {
            @Override
            public boolean present() {
                var current = inventory.getItem(slot);
                return current != null && current.isSimilar(single);
            }

            @Override
            public boolean take() {
                var current = inventory.getItem(slot);
                if (current == null || !current.isSimilar(single)) {
                    return false;
                }
                if (current.getAmount() == 1) {
                    inventory.clear(slot);
                } else {
                    current.setAmount(current.getAmount() - 1);
                    inventory.setItem(slot, current);
                }
                player.saveData();
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- 현금다발 아이템

    Long principalOf(ItemStack stack) {
        return stack.getItemMeta().getPersistentDataContainer().get(principalKey, PersistentDataType.LONG);
    }

    String bundleIdOf(ItemStack stack) {
        return stack.getItemMeta().getPersistentDataContainer().get(bundleKey, PersistentDataType.STRING);
    }

    /**
     * 감정 성공 보상 지급 (감정 진행이 부른다). 나온 현금다발은 얻을 때 원금을 한 번 정해 기록한다 (전당포 기획서 다):
     * 고유 ID가 있어 뒷거래의 복제 방지를 받는다. 지급한 것의 표시 목록을 돌려준다. 저장은 호출자가 한다.
     */
    List<String> give(Player player, Map<String, Integer> contents) {
        var got = new ArrayList<String>();
        contents.forEach((id, count) -> {
            if (desk.rules().cash().containsKey(id)) {
                for (int i = 0; i < count; i++) {
                    CustomItems.give(player, stampedCash(id));
                }
            } else {
                CustomItems.give(player, CustomItems.create(id, count));
            }
            got.add(CustomItems.displayName(id) + " " + count + "개");
        });
        return got;
    }

    /** 원금을 추첨해 기록한 현금다발 1개. 고유 ID가 있어 서로 겹치지 않는다. */
    ItemStack stampedCash(String kind) {
        long principal = desk.rules().cash().get(kind).roll(ThreadLocalRandom.current());
        var item = CustomItems.create(kind, 1);
        item.editMeta(meta -> {
            meta.getPersistentDataContainer().set(principalKey, PersistentDataType.LONG, principal);
            meta.getPersistentDataContainer().set(bundleKey, PersistentDataType.STRING, UUID.randomUUID().toString());
            var lore = new ArrayList<Component>(meta.hasLore() ? Objects.requireNonNull(meta.lore()) : List.of());
            lore.add(messages.get("pawnshop.cash-lore", "principal", principal).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return item;
    }

    // ---------------------------------------------------------------- 화면 값 (PlaceholderAPI)

    /** 화면 값용 스냅샷. 메인 스레드에서 부른다 ({@link PawnBoard}가 그렇게 부른다). */
    PawnBoard.Snapshot snapshot(UUID playerId) {
        var player = plugin.getServer().getPlayer(playerId);
        if (player == null) {
            return PawnBoard.Snapshot.CLOSED;
        }
        var held = new LinkedHashMap<String, Integer>();
        var ids = new java.util.LinkedHashSet<String>();
        ids.addAll(desk.rules().prices().keySet());
        ids.addAll(desk.rules().appraisals().keySet());
        for (var id : ids) {
            held.put(kr.shkworld.shktown.core.pawn.PawnCommandLine.shortId(id), CustomItems.count(player, id));
        }
        var cash = new ArrayList<PawnBoard.Cash>();
        for (var stack : player.getInventory().getStorageContents()) {
            var kind = CustomItems.id(stack);
            var rule = desk.rules().cash().get(kind);
            if (rule == null) {
                continue;
            }
            Long principal = principalOf(stack);
            String id = bundleIdOf(stack);
            if (principal == null || id == null || !rule.known(principal) || desk.exchanged(id)) {
                continue;
            }
            cash.add(PawnBoard.row(rule, kind, id, principal));
        }
        return new PawnBoard.Snapshot(status() == PawnCounter.Status.OPEN, held, cash);
    }

    /** 이 플레이어가 지금 교환할 수 있는 다발의 ID (명령 탭 완성용). */
    List<String> exchangeableIds(UUID playerId) {
        return snapshot(playerId).cash().stream().map(PawnBoard.Cash::id).toList();
    }
}
