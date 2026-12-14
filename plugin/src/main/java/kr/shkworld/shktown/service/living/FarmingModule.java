package kr.shkworld.shktown.service.living;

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
import net.milkbowl.vault.economy.Economy;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.util.Arrays;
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
    private final FarmingRules rules;
    private final FarmingStorage storage;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final FarmingListener listener;
    private final LifeLicenseRepository licenses;
    private final Messages messages;
    /** 영수증 결제를 쓸 수 없으면 null (기존 출금 경로). */
    private kr.shkworld.shktown.service.economy.ItemPurchases purchases;
    private String currency = "";

    private kr.shkworld.shktown.command.settings.SettingsMenu settingsMenu;

    /** 통합 설정 메뉴(/설정)에 미성숙 작물 보호 토글을 등록한다. 메뉴는 start 때 연결된다. */
    public void settings(kr.shkworld.shktown.command.settings.SettingsMenu menu) {
        this.settingsMenu = menu;
    }

    public void purchases(kr.shkworld.shktown.service.economy.ItemPurchases purchases, String currency) {
        this.purchases = purchases;
        this.currency = currency;
    }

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
        // 씨앗·작물·낫·서류가 없으면 농사가 성립하지 않으므로 시작하지 않는다.
        for (var crop : rules.crops().values()) {
            CustomItems.create(crop.seed(), 1);
            CustomItems.create(crop.item(), 1);
        }
        rules.sickles().keySet().forEach(id -> CustomItems.create(id, 1));
        rules.deeds().values().forEach(deed -> CustomItems.create(deed.item(), 1));
        if (rules.zone() == null) {
            plugin.getLogger().warning("농사 구역(farming.yml zone)이 없어 어디에서도 작물을 심을 수 없습니다.");
        } else if (rules.plots().isEmpty()) {
            plugin.getLogger().warning("농지(farming.yml plots)가 없어 농지를 구매할 수 없습니다.");
        }
        var listener = new FarmingListener(plugin, rules, storage, licenses, tasks, gate, Clock.systemUTC(), messages, visuals, settings);
        return new FarmingModule(plugin, rules, storage, tasks, gate, listener, licenses, messages);
    }

    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        listener.preferences(preferences);
    }

    /** 미성숙 작물 보호 상태(메모리만 읽는다). PlaceholderAPI `%shktown_setting_farm%`이 쓴다. */
    public boolean protectsUnripe(java.util.UUID player) {
        return listener.protectsUnripe(player);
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
                sender.sendMessage(ServiceGate.REFUSAL);
                return true;
            }
            try {
                handler.handle(sender, args);
            } catch (IllegalStateException error) {
                sender.sendMessage(error.getMessage());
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
            sender.sendMessage(messages.get("common.player-only"));
            return;
        }
        if (args.length == 1 && args[0].equals("켜기")) {
            listener.setProtection(player, true);
        } else if (args.length == 1 && args[0].equals("끄기")) {
            listener.setProtection(player, false);
        } else {
            player.sendMessage(messages.get(listener.protectsUnripe(player.getUniqueId())
                    ? "living.farming.protect-status-on" : "living.farming.protect-status-off"));
        }
    }

    // ---------- /농지 [서류구매 <1|2>] ----------

    private void plots(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return;
        }
        if (args.length == 2 && args[0].equals("서류구매")) {
            buyDeed(player, args[1]);
            return;
        }
        if (args.length != 0) {
            player.sendMessage(messages.get("living.farming.plot-usage"));
            return;
        }
        var id = player.getUniqueId();
        for (int slot = 1; slot <= 2; slot++) {
            int current = slot;
            listener.ownedSlot(id, slot).flatMap(rules::plot).ifPresentOrElse(
                    plot -> player.sendMessage(messages.get("living.farming.plot-slot", "slot", current, "plot", plot.id(),
                            "world", plot.world(), "x", plot.x(), "y", plot.y(), "z", plot.z())),
                    () -> player.sendMessage(messages.get("living.farming.plot-slot-empty", "slot", current)));
        }
        var here = player.getLocation();
        rules.plotAtColumn(here.getWorld().getName(), here.getBlockX(), here.getBlockZ()).ifPresent(plot -> {
            var owner = listener.owners.get(plot.id());
            player.sendMessage(messages.get(owner == null ? "living.farming.plot-here-free"
                    : owner.player().equals(id) ? "living.farming.plot-here-mine" : "living.farming.plot-here-other",
                    "plot", plot.id()));
        });
    }

    /** 서류 구매 (DEC-004). 사용할 수 없는 서류를 사지 않게 조건을 먼저 확인한다 (중복 구매로 인한 금전 손실 방지). */
    private void buyDeed(Player player, String raw) {
        int slot = "1".equals(raw) ? 1 : "2".equals(raw) ? 2 : 0;
        if (slot == 0) {
            player.sendMessage(messages.get("living.farming.deed-usage"));
            return;
        }
        var id = player.getUniqueId();
        if (tasks.busy(id)) {
            player.sendMessage(messages.get("common.busy"));
            return;
        }
        if (refuseDeed(player, slot)) {
            return;
        }
        var rule = rules.deeds().get(slot);
        tasks.run(player, connection -> licenses.findProgress(connection, id, LicenseType.FARMING),
                progress -> {
                    if (!player.isOnline() || !gate.accepting()) {
                        return;
                    }
                    if (progress.isEmpty()) {
                        player.sendMessage(messages.get("living.farming.license-required"));
                        return;
                    }
                    if (progress.get().grade() > rule.grade()) {
                        player.sendMessage(messages.get("living.farming.deed-grade", "grade", rule.grade(), "slot", slot));
                        return;
                    }
                    // 조회 사이에 상태가 바뀌었을 수 있어 출금 직전에 다시 확인한다.
                    if (refuseDeed(player, slot)) {
                        return;
                    }
                    try {
                        var deed = listener.deeds().create(slot, player);
                        if (!CustomItems.canReceive(player, deed)) {
                            player.sendMessage(messages.get("living.farming.deed-no-space"));
                            return;
                        }
                        if (purchases != null && purchases.available()) {
                            // S13: 영수증 결제 + 작업 기록. 서류는 소유자·슬롯별로 중복 요청을 막는다.
                            var request = new kr.shkworld.shktown.service.economy.ItemPurchaseService.Request(id,
                                    "deed:" + slot, rule.item(), 1, java.math.BigDecimal.valueOf(rule.price()), currency);
                            purchases.buy(player, request, () -> {
                                CustomItems.give(player, deed);
                                player.saveData();
                            }, outcome -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                switch (outcome) {
                                    case CONFIRMED -> player.sendMessage(messages.get("living.farming.deed-purchased",
                                            "slot", slot, "price", rule.price()));
                                    case CANCELLED, UNAVAILABLE -> player.sendMessage(
                                            messages.get("living.farming.deed-purchase-failed"));
                                    case DUPLICATE -> player.sendMessage(messages.get("common.busy"));
                                    case HELD -> player.sendMessage(messages.get("common.purchase-held"));
                                    case RECORD_FAILED -> player.sendMessage(messages.get("common.purchase-record-failed"));
                                }
                            });
                            return;
                        }
                        if (!economy().withdrawPlayer(player, rule.price()).transactionSuccess()) {
                            player.sendMessage(messages.get("living.farming.deed-purchase-failed"));
                            return;
                        }
                        CustomItems.give(player, deed);
                        player.saveData();
                        player.sendMessage(messages.get("living.farming.deed-purchased", "slot", slot,
                                "price", rule.price()));
                    } catch (IllegalStateException error) {
                        player.sendMessage(error.getMessage());
                    }
                }, () -> player.sendMessage(messages.get("living.farming.deed-unavailable")));
    }

    private boolean refuseDeed(Player player, int slot) {
        var id = player.getUniqueId();
        if (listener.ownedSlot(id, slot).isPresent()) {
            player.sendMessage(messages.get("living.farming.deed-not-needed", "slot", slot));
            return true;
        }
        if (listener.deeds().holds(player, slot)) {
            player.sendMessage(messages.get("living.farming.deed-held", "slot", slot));
            return true;
        }
        return false;
    }

    // ---------- /농지관리 정보|회수 (DEC-013, 운영진) ----------

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shktown.farming.admin")) {
            sender.sendMessage(messages.get("common.no-permission"));
            return;
        }
        if (args.length < 2 || !(args[0].equals("정보") || args[0].equals("회수"))
                || (args[0].equals("회수") && args.length < 3)) {
            sender.sendMessage(messages.get("living.farming.admin-usage"));
            return;
        }
        var plot = rules.plot(args[1]);
        if (plot.isEmpty()) {
            sender.sendMessage(messages.get("living.farming.admin-unknown-plot", "plot", args[1]));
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
        String reason = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
        UUID actor = sender instanceof Player player ? player.getUniqueId() : SYSTEM;
        if (tasks.busy(actor)) {
            sender.sendMessage(messages.get("common.busy"));
            return;
        }
        String plotId = plot.get().id();
        tasks.run(actor, connection -> storage.revoke(connection, plotId), owner -> {
            if (owner.isEmpty()) {
                sender.sendMessage(messages.get("living.farming.admin-unowned", "plot", plotId));
                return;
            }
            // DB(소유권·재배 기록)를 지운 뒤 같은 콜백에서 캐시와 실제 작물을 정리한다 (세 가지가 어긋나지 않게).
            listener.owners.remove(plotId);
            listener.clearPlot(plot.get());
            plugin.getLogger().warning("농지 회수: plot=" + plotId + ", owner=" + owner.get().player() + ", slot="
                    + owner.get().slot() + ", by=" + sender.getName() + ", reason=" + reason);
            sender.sendMessage(messages.get("living.farming.admin-revoked", "plot", plotId));
        }, () -> sender.sendMessage(messages.get("living.farming.admin-revoke-failed")));
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            throw new IllegalStateException("Vault 경제 시스템에 연결되어 있지 않습니다.");
        }
        return registration.getProvider();
    }
}
