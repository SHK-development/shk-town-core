package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.command.npc.NpcDeals;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.integration.customcrops.FarmingGuard;
import kr.shkworld.shktown.listener.living.FarmingListener;
import kr.shkworld.shktown.persistence.living.FarmingStorage;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 농사 입구 (farming.md 3.1). {@link #prepare}가 필수 아이템을 확인하고(실패 시 예외 → 농사만 꺼짐), {@link #start}가
 * 농지 소유·재배 기록을 불러온 뒤 리스너·명령을 연결하고 {@link FarmingGuard}를 활성화한다.
 */
public final class FarmingModule {
    /** 플레이어와 무관한 농사 DB 작업(시작 시 불러오기, 콘솔 회수)의 처리 중 표시 키. */
    private static final UUID SYSTEM = new UUID(0, 0);

    private final JavaPlugin plugin;
    private FarmingRules rules;
    private final FarmingStorage storage;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final FarmingListener listener;
    private final LifeLicenseRepository licenses;
    private final Messages messages;
    /** 영수증 결제를 쓸 수 없으면 null (기존 출금 경로). */
    private kr.shkworld.shktown.service.economy.ItemPurchases purchases;
    private volatile kr.shkworld.shktown.service.audit.AdminAudit audit;
    private String currency = "";

    private kr.shkworld.shktown.command.settings.SettingsMenu settingsMenu;

    /** 통합 설정 메뉴(/설정)에 미성숙 작물 보호 토글을 등록한다. 메뉴는 start 때 연결된다. */
    public void settings(kr.shkworld.shktown.command.settings.SettingsMenu menu) {
        this.settingsMenu = menu;
    }

    /** 운영진 회수의 사유·기록 (operations.md 8.2). 설정 전에는 회수를 받지 않는다. */
    public void audit(kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
    }

    /** 농지 서류는 NPC 창에서만 판다. */
    public void npc(NpcDeals npc) {
        this.npc = npc;
    }

    public void purchases(kr.shkworld.shktown.service.economy.ItemPurchases purchases, String currency) {
        this.purchases = purchases;
        this.currency = currency;
    }

    private NpcDeals npc;

    private FarmingModule(JavaPlugin plugin, FarmingRules rules, FarmingStorage storage, PlayerTasks tasks,
                          ServiceGate gate, FarmingListener listener, LifeLicenseRepository licenses, Messages messages) {
        this.plugin = plugin;
        this.rules = rules;
        this.storage = storage;
        this.tasks = tasks;
        this.gate = gate;
        this.listener = listener;
        this.licenses = licenses;
        this.messages = messages;
    }

    public static FarmingModule prepare(JavaPlugin plugin, FarmingRules rules, FarmingStorage storage,
                                        LifeLicenseRepository licenses, PlayerTasks tasks, ServiceGate gate,
                                        Messages messages,
                                        kr.shkworld.shktown.listener.living.Visuals visuals,
                                        kr.shkworld.shktown.persistence.PlayerSettingsStorage settings) {
        verify(plugin, rules);
        var listener = new FarmingListener(plugin, rules, storage, licenses, tasks, gate, Clock.systemUTC(), messages, visuals, settings);
        return new FarmingModule(plugin, rules, storage, tasks, gate, listener, licenses, messages);
    }

    /** 씨앗·작물·낫·서류가 없으면 농사가 성립하지 않는다: 예외 (시작하지 않거나, 다시 읽기를 거절한다). */
    private static void verify(JavaPlugin plugin, FarmingRules rules) {
        for (var crop : rules.crops().values()) {
            CustomItems.create(crop.seed(), 1);
            CustomItems.create(crop.item(), 1);
        }
        rules.sickles().keySet().forEach(id -> CustomItems.create(id, 1));
        rules.deeds().values().forEach(deed -> CustomItems.create(deed.item(), 1));
        for (String name : rules.potSoil()) {
            var material = org.bukkit.Material.getMaterial(name); // CraftEngine 블록 ID는 null
            if (material != null && (!material.isBlock() || material.isAir())) {
                throw new IllegalArgumentException("농사 pot-soil에 쓸 수 없는 블록입니다: " + name);
            }
        }
        if (rules.zone() == null) {
            plugin.getLogger().warning("농사 구역(farming.yml zone)이 없어 어디에서도 작물을 심을 수 없습니다.");
        } else if (rules.plots().isEmpty()) {
            plugin.getLogger().warning("농지(farming.yml plots)가 없어 농지를 구매할 수 없습니다.");
        }
    }

    /** 다시 읽은 규칙을 확인하고 적용할 일을 돌려준다. 쓸 수 없으면 예외 (이전 규칙 유지). */
    public Runnable reload(FarmingRules next, kr.shkworld.shktown.listener.living.Visuals visuals) {
        verify(plugin, next);
        listener.check(next);
        return () -> {
            rules = next;
            listener.rules(next, visuals);
        };
    }

    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        listener.preferences(preferences);
    }

    public void dex(DexRecorder dex) {
        listener.dex(dex);
    }

    public void playEvents(kr.shkworld.shktown.service.alpha.PlayEvents events) {
        listener.playEvents(events);
    }

    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        listener.buffs(buffs);
    }

    /** 미성숙 작물 보호 상태(메모리만 읽는다). PlaceholderAPI `%shktown_setting_farm%`이 쓴다. */
    public boolean protectsUnripe(java.util.UUID player) {
        return listener.protectsUnripe(player);
    }

    /** 농지 서류 화면의 값. 메인 스레드에서만 부른다. 다음 서류는 아직 농지가 없는 가장 앞 번호다. */
    String screenValue(UUID player, String key) {
        var next = rules.deeds().keySet().stream().sorted().filter(slot -> listener.ownedSlot(player, slot).isEmpty()).findFirst()
                .map(rules.deeds()::get);
        return switch (key) {
            case "plot_count" -> String.valueOf(listener.owners.values().stream().filter(owner -> owner.player().equals(player)).count());
            case "next_slot" -> next.map(deed -> String.valueOf(deed.slot())).orElse("");
            case "next_price" -> next.map(deed -> kr.shkworld.shktown.core.common.Won.format(deed.price())).orElse("");
            case "next_price_raw" -> next.map(deed -> String.valueOf(deed.price())).orElse("");
            case "next_grade" -> next.map(deed -> String.valueOf(deed.grade())).orElse("");
            case "next_state" -> next.map(deed -> deedState(player, deed)).orElse("max");
            default -> null;
        };
    }

    /** {@link #buyDeed}가 살 수 있다고 보는 조건과 같다. */
    private String deedState(UUID id, FarmingRules.Deed deed) {
        var player = plugin.getServer().getPlayer(id);
        if (player == null || !listener.active() || !gate.accepting()
                || !kr.shkworld.shktown.service.economy.ItemPurchases.usable(purchases)) {
            return "closed";
        }
        if (listener.deeds().holds(player, deed.slot())) {
            return "held";
        }
        var grade = listener.grade(id);
        return grade == null || grade > deed.grade() ? "grade" : "open";
    }

    /** 소유·기록을 비동기로 불러온 뒤 메인 스레드에서 연결한다. 불러오지 못하면 농사는 꺼진 채로 남는다 (가드 비활성). */
    public void start(FarmingGuard guard, Runnable enableCommands) {
        record Loaded(Map<String, FarmingStorage.Owner> owners, java.util.List<FarmingStorage.CropRecord> crops) {}
        tasks.run(SYSTEM, connection -> new Loaded(storage.owners(connection), storage.crops(connection)), loaded -> {
            try {
                enableCommands.run();
                bind("농지", this::plots);
                bind("농지관리", this::admin);
                bind("농사보호", this::protection);
                listener.register(loaded.owners(), loaded.crops());
                registerSetting();
                guard.activate();
                plugin.getLogger().info("농사를 켰습니다. 농지 " + rules.plots().size() + "개, 소유 " + loaded.owners().size()
                        + "개, 재배 기록 " + loaded.crops().size() + "개.");
            } catch (RuntimeException error) {
                plugin.getLogger().log(Level.SEVERE, "농사를 켜지 못했습니다. 농사 심기·수확은 차단됩니다.", error);
            }
        }, () -> plugin.getLogger().severe("농지·재배 기록을 불러오지 못해 농사를 켜지 않습니다. 농사 심기·수확은 차단됩니다."));
    }

    @FunctionalInterface
    private interface Handler {
        void handle(CommandSender sender, String[] args);
    }

    private void bind(String name, Handler handler) {
        Objects.requireNonNull(plugin.getCommand(name), "plugin.yml에 없는 명령: " + name).setExecutor((sender, command, label, args) -> {
            if (!gate.accepting()) {
                messages.show(sender, gate.refusal());
                return true;
            }
            try {
                handler.handle(sender, args);
            } catch (IllegalStateException error) {
                messages.show(sender, error.getMessage());
            }
            return true;
        });
    }

    private void registerSetting() {
        if (settingsMenu == null) {
            return;
        }
        settingsMenu.register(new kr.shkworld.shktown.command.settings.SettingsMenu.Toggle() {
            @Override
            public String id() {
                return FarmingListener.PROTECT_KEY;
            }

            @Override
            public net.kyori.adventure.text.Component title() {
                return messages.get("living.farming.setting-title");
            }

            @Override
            public net.kyori.adventure.text.Component description() {
                return messages.get("living.farming.setting-desc");
            }

            @Override
            public boolean enabled(Player player) {
                return listener.protectsUnripe(player.getUniqueId());
            }

            @Override
            public void set(Player player, boolean on, Runnable done) {
                listener.setProtection(player, on, done);
            }
        });
    }

    // ---------- /농사보호 [켜기|끄기] ----------

    private void protection(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        if (args.length == 1 && args[0].equals("켜기")) {
            listener.setProtection(player, true);
        } else if (args.length == 1 && args[0].equals("끄기")) {
            listener.setProtection(player, false);
        } else {
            messages.send(player, listener.protectsUnripe(player.getUniqueId())
                    ? "living.farming.protect-status-on" : "living.farming.protect-status-off");
        }
    }

    // ---------- /농지 [서류구매 <번호>] ----------

    private void plots(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return;
        }
        if (args.length == 2 && args[0].equals("서류구매")) {
            if (!npc.refuses(player)) {
                buyDeed(player, args[1]);
            }
            return;
        }
        if (args.length != 0) {
            messages.send(player, "living.farming.plot-usage");
            return;
        }
        var id = player.getUniqueId();
        for (int slot : rules.deeds().keySet().stream().sorted().toList()) {
            int current = slot;
            listener.ownedSlot(id, slot).flatMap(rules::plot).ifPresentOrElse(
                    plot -> messages.send(player, "living.farming.plot-slot", "slot", current,
                            "world", plot.world(), "x", plot.x(), "y", plot.y(), "z", plot.z()),
                    () -> messages.send(player, "living.farming.plot-slot-empty", "slot", current));
        }
        var here = player.getLocation();
        rules.plotAtColumn(here.getWorld().getName(), here.getBlockX(), here.getBlockZ()).ifPresent(plot -> {
            var owner = listener.owners.get(plot.id());
            messages.send(player, owner == null ? "living.farming.plot-here-free"
                    : owner.player().equals(id) ? "living.farming.plot-here-mine" : "living.farming.plot-here-other");
        });
    }

    /** 서류 구매 (DEC-004). 사용할 수 없는 서류를 사지 않게 조건을 먼저 확인한다 (중복 구매로 인한 금전 손실 방지). */
    private void buyDeed(Player player, String raw) {
        int slot = raw.matches("[1-9]") ? Integer.parseInt(raw) : 0;
        if (!rules.deeds().containsKey(slot)) {
            messages.send(player, "living.farming.deed-usage");
            return;
        }
        var id = player.getUniqueId();
        if (tasks.busy(id)) {
            messages.send(player, "common.busy");
            return;
        }
        if (refuseDeed(player, slot)) {
            return;
        }
        // POL-087 (D-021 A): 영수증 결제를 쓸 수 없으면 기록 없는 직접 출금으로 팔지 않는다.
        if (!kr.shkworld.shktown.service.economy.ItemPurchases.usable(purchases)) {
            messages.send(player, "common.purchase-unavailable");
            return;
        }
        var rule = rules.deeds().get(slot);
        tasks.run(player, connection -> licenses.findProgress(connection, id, LicenseType.FARMING),
                progress -> {
                    if (!player.isOnline() || !gate.accepting()) {
                        return;
                    }
                    if (progress.isEmpty()) {
                        messages.send(player, "living.farming.license-required");
                        return;
                    }
                    if (progress.get().grade() > rule.grade()) {
                        messages.send(player, "living.farming.deed-grade", "grade", rule.grade(), "slot", slot);
                        return;
                    }
                    // 조회 사이에 상태가 바뀌었을 수 있어 출금 직전에 다시 확인한다.
                    if (refuseDeed(player, slot)) {
                        return;
                    }
                    try {
                        var deed = listener.deeds().create(slot, player);
                        if (!CustomItems.canReceive(player, deed)) {
                            messages.send(player, "living.farming.deed-no-space");
                            return;
                        }
                        // S13: 영수증 결제 + 작업 기록. 서류는 소유자·슬롯별로 중복 요청을 막는다. MeowEco가 그 사이 꺼졌으면
                        // 출금을 시도하지 않고 CANCELLED로 끝난다.
                        var request = new kr.shkworld.shktown.service.economy.ItemPurchaseService.Request(id,
                                "deed:" + slot, rule.item(), 1, java.math.BigDecimal.valueOf(rule.price()), currency);
                        purchases.buy(player, request, () -> {
                            CustomItems.give(player, deed);
                            player.saveData();
                        }, (outcome, txId) -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            switch (outcome) {
                                case CONFIRMED -> messages.send(player, "living.farming.deed-purchased",
                                        "slot", slot, "price", rule.price());
                                case CANCELLED, UNAVAILABLE -> messages.show(player, 
                                        messages.get("living.farming.deed-purchase-failed"));
                                case DUPLICATE -> messages.send(player, "common.busy");
                                case HELD -> messages.tellPayment(player, txId, "common.purchase-held");
                                case RECORD_FAILED -> messages.tellPayment(player, txId, "common.purchase-record-failed");
                            }
                        });
                    } catch (IllegalStateException error) {
                        messages.show(player, error.getMessage());
                    }
                }, () -> messages.send(player, "living.farming.deed-unavailable"));
    }

    private boolean refuseDeed(Player player, int slot) {
        var id = player.getUniqueId();
        if (listener.ownedSlot(id, slot).isPresent()) {
            messages.send(player, "living.farming.deed-not-needed", "slot", slot);
            return true;
        }
        if (listener.deeds().holds(player, slot)) {
            messages.send(player, "living.farming.deed-held", "slot", slot);
            return true;
        }
        return false;
    }

    // ---------- /농지관리 정보|회수 (DEC-013, 운영진) ----------

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shktown.farming.admin")) {
            messages.send(sender, "common.no-permission");
            return;
        }
        if (args.length < 2 || !(args[0].equals("정보") || args[0].equals("회수"))
                || (args[0].equals("회수") && args.length < 3)) {
            messages.send(sender, "living.farming.admin-usage");
            return;
        }
        var plot = rules.plot(args[1]);
        if (plot.isEmpty()) {
            messages.send(sender, "living.farming.admin-unknown-plot", "plot", args[1]);
            return;
        }
        if (args[0].equals("정보")) {
            var owner = listener.owners.get(plot.get().id());
            long count = listener.crops.values().stream().filter(r -> r.plot().equals(plot.get().id())).count();
            var p = plot.get();
            sender.sendMessage(owner == null
                    ? messages.get("living.farming.admin-info-unowned", "plot", p.id(), "world", p.world(),
                            "x", p.x(), "y", p.y(), "z", p.z(), "count", count)
                    : messages.get("living.farming.admin-info", "plot", p.id(), "world", p.world(),
                            "x", p.x(), "y", p.y(), "z", p.z(), "owner", owner.player(), "slot", owner.slot(),
                            "count", count));
            return;
        }
        if (audit == null) {
            messages.send(sender, "living.farming.admin-revoke-failed");
            return;
        }
        var request = audit.request(sender, "farming.revoke", args, 2);
        if (request == null) {
            return;
        }
        UUID actor = sender instanceof Player player ? player.getUniqueId() : SYSTEM;
        if (tasks.busy(actor)) {
            messages.send(sender, "common.busy");
            return;
        }
        String plotId = plot.get().id();
        tasks.run(actor, connection -> storage.revoke(connection, plotId), owner -> {
            if (owner.isEmpty()) {
                messages.send(sender, "living.farming.admin-unowned", "plot", plotId);
                return;
            }
            // DB(소유권·재배 기록)를 지운 뒤 같은 콜백에서 캐시와 실제 작물을 정리한다 (세 가지가 어긋나지 않게).
            listener.owners.remove(plotId);
            listener.updateSigns();
            listener.clearPlot(plot.get());
            // 회수는 저장소가 자기 트랜잭션으로 끝냈다: 반영된 뒤 별도로 기록한다.
            audit.recordAsync(request.done(owner.get().player(), plotId, "농지 회수 (슬롯 " + owner.get().slot() + ")",
                    "소유 " + owner.get().player(), "미소유"));
            messages.send(sender, "living.farming.admin-revoked", "plot", plotId);
        }, () -> messages.send(sender, "living.farming.admin-revoke-failed"));
    }
}
