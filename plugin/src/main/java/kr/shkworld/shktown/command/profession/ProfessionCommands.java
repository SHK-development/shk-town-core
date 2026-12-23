package kr.shkworld.shktown.command.profession;

import kr.shkworld.shktown.command.npc.NpcDeals;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.license.PromotionInventory;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.service.license.PromotionService;
import kr.shkworld.shktown.service.profession.Certificates;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * {@code /목공}, {@code /제련} (전문 직업, NPC command 트레이트로 호출): 정보, 라이센스구매, 승급. 결제는 생활 라이센스와 같은
 * 영수증 거래(PromotionService)를 쓴다. 구매하면 자격증 아이템을 받고, 자격증을 우클릭해야 장착된다.
 */
public final class ProfessionCommands implements CommandExecutor {
    private final JavaPlugin plugin;
    private final LicenseType license;
    /** 지금 설정. 다시 읽기로 바뀌므로 쓰는 순간마다 받는다 (메인 스레드). */
    private final Supplier<ProfessionConfig> current;
    private final PromotionService promotions;
    private final ProfessionalProgressRepository progress;
    private final Certificates certificates;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;
    private final String currency;
    /** 다른 전문 직업의 표시 이름 (선행 이력 안내용). 설정의 name을 읽는다. */
    private final java.util.function.Function<LicenseType, String> professionNames;
    private final NpcDeals npc;

    public ProfessionCommands(JavaPlugin plugin, LicenseType license, Supplier<ProfessionConfig> current,
                              PromotionService promotions,
                              ProfessionalProgressRepository progress, Certificates certificates, PlayerTasks tasks,
                              ServiceGate gate, Messages messages, String currency,
                              java.util.function.Function<LicenseType, String> professionNames, NpcDeals npc) {
        this.plugin = plugin;
        this.license = license;
        this.current = current;
        this.promotions = promotions;
        this.progress = progress;
        this.certificates = certificates;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
        this.currency = currency;
        this.professionNames = professionNames;
        this.npc = npc;
    }

    public void enable(String command) {
        Objects.requireNonNull(plugin.getCommand(command), "plugin.yml에 없는 명령: " + command).setExecutor(this);
    }

    private ProfessionConfig profession() {
        return current.get();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return true;
        }
        if (tasks.busy(player.getUniqueId())) {
            messages.send(player, "common.busy");
            return true;
        }
        String sub = args.length == 0 ? "정보" : args[0];
        switch (sub) {
            case "정보" -> info(player);
            case "라이센스구매" -> {
                if (!npc.refuses(player)) {
                    purchase(player);
                }
            }
            case "승급" -> promote(player);
            default -> messages.send(player, "profession.usage", "command", label);
        }
        return true;
    }

    private void info(Player player) {
        var id = player.getUniqueId();
        tasks.run(player, c -> progress.find(c, id, license), found -> {
            if (found.isEmpty()) {
                messages.send(player, "profession.info-none", "job", profession().name());
                return;
            }
            var p = found.get();
            var rule = profession().promotions().get(p.grade());
            messages.send(player, "profession.info", "job", profession().name(), "grade", p.grade().label(),
                    "xp", p.experience(), "need", rule == null ? "-" : String.valueOf(rule.xp()),
                    "state", net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(
                            messages.get(p.active() ? "profession.state-equipped"
                                    : p.owned() ? "profession.state-owned" : "profession.state-relinquished")));
        }, () -> unavailable(player));
    }

    private void purchase(Player player) {
        var rule = profession().purchase().orElse(null);
        if (rule == null) {
            messages.send(player, "common.not-ready");
            return;
        }
        if (promotions == null || !promotions.paymentsAvailable()) {
            messages.send(player, "living.job.payments-unavailable");
            return;
        }
        var id = player.getUniqueId();
        tasks.run(player, c -> {
            boolean owned = progress.owns(c, id, license);
            var required = license.requiredHistory();
            // 취득 이력 = 성장 기록 존재 (해제해도 남는다)
            boolean met = required.isEmpty() || progress.find(c, id, required.get()).isPresent();
            return new PurchaseState(owned, met, required.orElse(null));
        }, state -> {
            if (!player.isOnline()) {
                return;
            }
            if (state.owned()) {
                messages.send(player, "profession.license-owned", "job", profession().name());
                return;
            }
            if (!state.historyMet()) {
                // 결제 전에 거절한다. 이력은 해제해도 남으므로 이 시점의 확인이 결제까지 유지된다.
                messages.send(player, "profession.history-required", "job", profession().name(),
                        "required", professionNames.apply(state.required()));
                return;
            }
            var materials = new HashMap<>(rule.materials());
            if (!CustomItems.has(player, materials)) {
                messages.send(player, "profession.purchase-requirements", "job", profession().name(),
                        "missing", CustomItems.shortages(player, materials), "price", String.format("%,d", rule.price()));
                return;
            }
            if (!CustomItems.canReceive(player, certificates.create(profession(), id))) {
                messages.send(player, "profession.no-space");
                return;
            }
            begin(player, new PromotionService.Request(id, license, ProfessionalGrade.GRADE_3.number(), 0,
                    BigDecimal.valueOf(rule.price()), currency, materials, PromotionService.Kind.PURCHASE));
        }, () -> unavailable(player));
    }

    /** 구매 전 조회 결과: 이미 보유, 선행 취득 이력 충족 여부, 선행 라이센스 ID. */
    private record PurchaseState(boolean owned, boolean historyMet, LicenseType required) {}

    private void promote(Player player) {
        if (promotions == null || !promotions.paymentsAvailable()) {
            messages.send(player, "living.job.payments-unavailable");
            return;
        }
        var id = player.getUniqueId();
        tasks.run(player, c -> progress.find(c, id, license), found -> {
            if (!player.isOnline()) {
                return;
            }
            if (found.isEmpty() || !found.get().owned()) {
                messages.send(player, "profession.license-required", "job", profession().name());
                return;
            }
            var grade = found.get().grade();
            var rule = profession().promotions().get(grade);
            if (rule == null) {
                messages.send(player, "living.job.max-grade");
                return;
            }
            if (!rule.available()) { // 아직 열리지 않은 승급: 돈·재료를 보지 않고 안내만 (THEFT-OPEN-001)
                messages.send(player, "profession.promotion-locked", "job", profession().name());
                return;
            }
            var materials = new HashMap<>(rule.materials());
            if (found.get().experience() < rule.xp() || !CustomItems.has(player, materials)) {
                var missing = new java.util.ArrayList<String>();
                if (found.get().experience() < rule.xp()) {
                    missing.add("경험치 " + found.get().experience() + "/" + rule.xp());
                }
                var items = CustomItems.shortages(player, materials);
                if (!items.isEmpty()) {
                    missing.add(items);
                }
                messages.send(player, "profession.promotion-requirements", "job", profession().name(),
                        "missing", String.join(", ", missing), "price", String.format("%,d", rule.price()));
                return;
            }
            begin(player, new PromotionService.Request(id, license, grade.number(), rule.xp(),
                    BigDecimal.valueOf(rule.price()), currency, materials));
        }, () -> unavailable(player));
    }

    /** ① 의도 기록·출금(비동기) → ② 재료 차감(메인) → ③ 결과 기록(비동기). 생활 라이센스와 같은 순서다. */
    private void begin(Player player, PromotionService.Request request) {
        if (!promotions.paymentsAvailable()) {
            messages.send(player, "living.job.payments-unavailable");
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        var id = player.getUniqueId();
        tasks.run(player, c -> promotions.start(c, request), start -> settle(id, start), () -> unavailable(player));
    }

    private void settle(UUID playerId, PromotionService.Start start) {
        if (start instanceof PromotionService.Start.Duplicate) {
            var player = plugin.getServer().getPlayer(playerId);
            if (player != null) {
                messages.send(player, "living.job.promotion-duplicate");
            }
            return;
        }
        var started = (PromotionService.Start.Started) start;
        var settlement = promotions.settle(started, inventory(playerId));
        tasks.run(playerId, c -> promotions.record(c, started, settlement), result -> {
            if (result == PromotionService.Result.HELD) {
                plugin.getLogger().warning(profession().name() + " " + started.request().kind() + " 보류: tx="
                        + started.txId() + ", player=" + playerId + ", " + settlement + ", debit=" + started.debit());
            }
            if (result == PromotionService.Result.PROMOTED) {
                plugin.getServer().getPluginManager().callEvent(
                        new LicenseGradeChangedEvent(playerId, license, true));
            }
            var player = plugin.getServer().getPlayer(playerId);
            if (result == PromotionService.Result.PURCHASED) {
                if (player == null) {
                    // 자격증은 /shkpro certificate로 다시 준다 (보유는 이미 기록됐다).
                    plugin.getLogger().warning(profession().name() + " 구매 완료 후 접속 종료로 자격증 미지급: player="
                            + playerId + ", tx=" + started.txId());
                    return;
                }
                CustomItems.give(player, certificates.create(profession(), playerId));
                player.saveData();
            }
            if (player == null) {
                return;
            }
            switch (result) {
                case PURCHASED -> messages.send(player, "profession.purchased", "job", profession().name());
                case PROMOTED -> messages.send(player, "profession.promoted", "job", profession().name(),
                        "grade", ProfessionalGrade.ofNumber(started.request().grade() - 1).label());
                case CANCELLED -> messages.send(player, started.request().kind() == PromotionService.Kind.PURCHASE
                        ? "living.job.license-cancelled" : "living.job.promotion-cancelled");
                case HELD -> messages.send(player, "living.job.promotion-held", "tx", started.txId());
            }
        }, () -> {
            plugin.getLogger().severe(profession().name() + " 결과 기록 실패, 거래가 INTENT로 남음: tx=" + started.txId()
                    + ", player=" + playerId + ", " + settlement + ", debit=" + started.debit());
            var player = plugin.getServer().getPlayer(playerId);
            if (player != null) {
                messages.send(player, "living.job.promotion-record-failed", "tx", started.txId());
            }
        });
    }

    private PromotionInventory inventory(UUID playerId) {
        return new PromotionInventory() {
            @Override
            public boolean online() {
                return plugin.getServer().getPlayer(playerId) != null;
            }

            @Override
            public boolean has(Map<String, Integer> materials) {
                return CustomItems.has(player(), materials);
            }

            @Override
            public void take(Map<String, Integer> materials) {
                CustomItems.take(player(), new HashMap<>(materials));
            }

            @Override
            public void save() {
                player().saveData();
            }

            private Player player() {
                return Objects.requireNonNull(plugin.getServer().getPlayer(playerId), "player offline");
            }
        };
    }

    private void unavailable(CommandSender sender) {
        messages.send(sender, "profession.unavailable", "job", profession().name());
    }
}
