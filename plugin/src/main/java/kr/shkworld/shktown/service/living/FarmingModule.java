package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.integration.customcrops.FarmingGuard;
import kr.shkworld.shktown.listener.living.FarmingListener;
import kr.shkworld.shktown.persistence.living.FarmingStorage;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.core.common.ServiceGate;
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

    private FarmingModule(JavaPlugin plugin, FarmingRules rules, FarmingStorage storage, PlayerTasks tasks,
                          ServiceGate gate, FarmingListener listener, LifeLicenseRepository licenses) {
        this.plugin = plugin;
        this.rules = rules;
        this.storage = storage;
        this.tasks = tasks;
        this.gate = gate;
        this.listener = listener;
        this.licenses = licenses;
    }

    public static FarmingModule prepare(JavaPlugin plugin, FarmingRules rules, FarmingStorage storage,
                                        LifeLicenseRepository licenses, PlayerTasks tasks, ServiceGate gate) {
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
        var listener = new FarmingListener(plugin, rules, storage, licenses, tasks, gate, Clock.systemUTC());
        return new FarmingModule(plugin, rules, storage, tasks, gate, listener, licenses);
    }

    /** 소유·기록을 비동기로 불러온 뒤 메인 스레드에서 연결한다. 불러오지 못하면 농사는 꺼진 채로 남는다 (가드 비활성). */
    public void start(FarmingGuard guard, Runnable enableCommands) {
        record Loaded(Map<String, FarmingStorage.Owner> owners, java.util.List<FarmingStorage.CropRecord> crops) {}
        tasks.run(SYSTEM, connection -> new Loaded(storage.owners(connection), storage.crops(connection)), loaded -> {
            try {
                enableCommands.run();
                bind("농지", this::plots);
                bind("농지관리", this::admin);
                listener.register(loaded.owners(), loaded.crops());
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

    // ---------- /농지 [서류구매 <1|2>] ----------

    private void plots(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("플레이어만 사용할 수 있습니다.");
            return;
        }
        if (args.length == 2 && args[0].equals("서류구매")) {
            buyDeed(player, args[1]);
            return;
        }
        if (args.length != 0) {
            player.sendMessage("사용법: /농지, /농지 서류구매 <1|2>");
            return;
        }
        var id = player.getUniqueId();
        for (int slot = 1; slot <= 2; slot++) {
            int current = slot;
            listener.ownedSlot(id, slot).flatMap(rules::plot).ifPresentOrElse(
                    plot -> player.sendMessage(current + "번째 농지: " + plot.id() + " (" + plot.world() + " " + plot.x() + ", "
                            + plot.y() + ", " + plot.z() + " 부터 5×5)"),
                    () -> player.sendMessage(current + "번째 농지: 없음"));
        }
        var here = player.getLocation();
        rules.plotAtColumn(here.getWorld().getName(), here.getBlockX(), here.getBlockZ()).ifPresent(plot -> {
            var owner = listener.owners.get(plot.id());
            player.sendMessage("지금 선 곳: 농지 " + plot.id() + " · " + (owner == null ? "주인 없음 (구매 가능)"
                    : owner.player().equals(id) ? "내 농지" : "다른 플레이어 소유"));
        });
    }

    /** 서류 구매 (DEC-004). 사용할 수 없는 서류를 사지 않게 조건을 먼저 확인한다 (중복 구매로 인한 금전 손실 방지). */
    private void buyDeed(Player player, String raw) {
        int slot = "1".equals(raw) ? 1 : "2".equals(raw) ? 2 : 0;
        if (slot == 0) {
            player.sendMessage("사용법: /농지 서류구매 <1|2>");
            return;
        }
        var id = player.getUniqueId();
        if (tasks.busy(id)) {
            player.sendMessage("이전 요청이 처리 중입니다.");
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
                        player.sendMessage("농사 라이센스가 필요합니다.");
                        return;
                    }
                    if (progress.get().grade() > rule.grade()) {
                        player.sendMessage("농사 " + rule.grade() + "급 이상이어야 " + slot + "번째 농지 구매 서류를 살 수 있습니다.");
                        return;
                    }
                    // 조회 사이에 상태가 바뀌었을 수 있어 출금 직전에 다시 확인한다.
                    if (refuseDeed(player, slot)) {
                        return;
                    }
                    try {
                        var deed = listener.deeds().create(slot, player);
                        if (!economy().withdrawPlayer(player, rule.price()).transactionSuccess()) {
                            player.sendMessage("농지 구매 서류를 사지 못했습니다. 잔액을 확인해주세요.");
                            return;
                        }
                        CustomItems.give(player, deed);
                        player.saveData();
                        player.sendMessage(slot + "번째 농지 구매 서류를 샀습니다 (" + rule.price()
                                + "원). 농사 구역의 빈 농지를 우클릭해 사용하세요.");
                    } catch (IllegalStateException error) {
                        player.sendMessage(error.getMessage());
                    }
                }, () -> player.sendMessage("농지 구매 서류 요청을 처리하지 못했습니다. 잠시 후 다시 시도해주세요."));
    }

    private boolean refuseDeed(Player player, int slot) {
        var id = player.getUniqueId();
        if (listener.ownedSlot(id, slot).isPresent()) {
            player.sendMessage("이미 " + slot + "번째 농지를 가지고 있어 서류가 필요하지 않습니다.");
            return true;
        }
        if (listener.deeds().holds(player, slot)) {
            player.sendMessage("이미 " + slot + "번째 농지 구매 서류를 가지고 있습니다. 먼저 사용해주세요.");
            return true;
        }
        return false;
    }

    // ---------- /농지관리 정보|회수 (DEC-013, 운영진) ----------

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shktown.farming.admin")) {
            sender.sendMessage("권한이 없습니다.");
            return;
        }
        if (args.length < 2 || !(args[0].equals("정보") || args[0].equals("회수"))
                || (args[0].equals("회수") && args.length < 3)) {
            sender.sendMessage("사용법: /농지관리 정보 <농지ID>, /농지관리 회수 <농지ID> <사유...>");
            return;
        }
        var plot = rules.plot(args[1]);
        if (plot.isEmpty()) {
            sender.sendMessage("없는 농지 ID입니다: " + args[1]);
            return;
        }
        if (args[0].equals("정보")) {
            var owner = listener.owners.get(plot.get().id());
            long count = listener.crops.values().stream().filter(r -> r.plot().equals(plot.get().id())).count();
            sender.sendMessage("농지 " + plot.get().id() + " · " + plot.get().world() + " " + plot.get().x() + ", "
                    + plot.get().y() + ", " + plot.get().z() + " · 소유자 "
                    + (owner == null ? "없음" : owner.player() + " (" + owner.slot() + "번째)") + " · 재배 기록 " + count + "개");
            return;
        }
        String reason = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
        UUID actor = sender instanceof Player player ? player.getUniqueId() : SYSTEM;
        if (tasks.busy(actor)) {
            sender.sendMessage("이전 요청이 처리 중입니다.");
            return;
        }
        String plotId = plot.get().id();
        tasks.run(actor, connection -> storage.revoke(connection, plotId), owner -> {
            if (owner.isEmpty()) {
                sender.sendMessage("주인이 없는 농지입니다: " + plotId);
                return;
            }
            // DB(소유권·재배 기록)를 지운 뒤 같은 콜백에서 캐시와 실제 작물을 정리한다 (세 가지가 어긋나지 않게).
            listener.owners.remove(plotId);
            listener.clearPlot(plot.get());
            plugin.getLogger().warning("농지 회수: plot=" + plotId + ", owner=" + owner.get().player() + ", slot="
                    + owner.get().slot() + ", by=" + sender.getName() + ", reason=" + reason);
            sender.sendMessage("농지 " + plotId + "을(를) 회수했습니다. 그 농지의 작물과 재배 기록도 지웠습니다.");
        }, () -> sender.sendMessage("농지 회수를 처리하지 못했습니다. 아무것도 바뀌지 않았습니다."));
    }

    private Economy economy() {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            throw new IllegalStateException("Vault 경제 시스템에 연결되어 있지 않습니다.");
        }
        return registration.getProvider();
    }
}
