package kr.shkworld.shktown.command.profession;

import kr.shkworld.shktown.command.credit.CreditShopCommands;
import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.license.ProfessionalLicenseService;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code /전문라이센스} 장비창 (임시, 명령): 슬롯 사용량·장착 목록, {@code 해제 <이름>} → {@code 해제 <이름> 확인},
 * {@code 슬롯확장} → {@code 슬롯확장 확인} (크레딧으로 한 칸, LICENSE-REQ-014). {@code 슬롯확장 조용히}는 채팅 없이 확인 대기만 만든다.
 * 해제하면 자격증(보유)은 사라지고 등급·경험치는 남는다 (공통 라이센스 §3.바, POLICIES-POL-018).
 */
public final class ProfessionalLicenseCommands implements CommandExecutor {
    private static final long CONFIRM_MILLIS = 30_000;

    private final JavaPlugin plugin;
    private final ProfessionalLicenseService licenses;
    private final Map<String, ProfessionConfig> professions;
    private final WorkbenchEngine workbench;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;
    private final kr.shkworld.shktown.persistence.credit.CreditStorage credits;
    private final Map<UUID, Pending> confirmations = new HashMap<>();
    /** 슬롯 확장 확인 대기: 안내한 시점의 추가 칸 수 (그 사이 바뀌면 결제하지 않는다). */
    private final Map<UUID, ExpansionPending> expansions = new HashMap<>();

    private record Pending(String license, long until) {}

    private record ExpansionPending(int extraSlots, long cost, long until) {}

    public ProfessionalLicenseCommands(JavaPlugin plugin, ProfessionalLicenseService licenses,
                                       Map<String, ProfessionConfig> professions, WorkbenchEngine workbench,
                                       PlayerTasks tasks, ServiceGate gate, Messages messages,
                                       kr.shkworld.shktown.persistence.credit.CreditStorage credits) {
        this.plugin = plugin;
        this.licenses = licenses;
        this.professions = professions;
        this.workbench = workbench;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
        this.credits = credits;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("전문라이센스"), "plugin.yml에 없는 명령: 전문라이센스").setExecutor(this);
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
        if (args.length == 0) {
            list(player);
            return true;
        }
        if (args[0].equals("슬롯확장") && args.length <= 2) {
            expand(player, args.length == 2 && args[1].equals("확인"), args.length == 2 && args[1].equals(CreditShopCommands.QUIET));
            return true;
        }
        if (!args[0].equals("해제") || args.length < 2 || args.length > 3) {
            messages.send(player, "professional.usage");
            return true;
        }
        var profession = find(args[1]);
        if (profession.isEmpty()) {
            messages.send(player, "professional.unknown", "name", args[1]);
            return true;
        }
        var id = player.getUniqueId();
        var license = profession.get().license();
        boolean confirmed = args.length == 3 && args[2].equals("확인");
        var pending = confirmations.get(id);
        if (!confirmed || pending == null || !pending.license().equals(license.getId())
                || pending.until() < System.currentTimeMillis()) {
            confirmations.put(id, new Pending(license.getId(), System.currentTimeMillis() + CONFIRM_MILLIS));
            if (args.length < 3 || !args[2].equals(CreditShopCommands.QUIET)) {   // 조용히: 폰이 자기 확인 화면을 쓴다
                messages.send(player, "professional.confirm-relinquish", "job", profession.get().name());
            }
            return true;
        }
        confirmations.remove(id);
        tasks.runSelfConnecting(id, () -> licenses.relinquish(id, license), result -> {
            if (result == ProfessionalLicenseService.Result.RELINQUISHED) {
                workbench.closeProfession(id, license.getId(), StopReason.NO_LICENSE);
                plugin.getLogger().info("전문 라이센스 해제: player=" + id + ", license=" + license.getId());
                messages.send(player, "professional.relinquished", "job", profession.get().name());
            } else {
                messages.send(player, "professional.not-equipped", "job", profession.get().name());
            }
        }, () -> messages.send(player, "professional.unavailable"));
        return true;
    }

    private void list(Player player) {
        var id = player.getUniqueId();
        record View(ProfessionalLicenseService.SlotUsage usage, List<ProfessionalLicenseService.EquippedLicense> equipped) {}
        tasks.runSelfConnecting(id, () -> new View(licenses.getSlotUsage(id), licenses.getEquippedLicenses(id)), view -> {
            messages.send(player, "professional.slots", "used", view.usage().used(),
                    "capacity", view.usage().capacity());
            if (view.usage().head()) {
                messages.send(player, "professional.head-slots", "capacity", view.usage().capacity());
            }
            if (view.equipped().isEmpty()) {
                messages.send(player, "professional.none-equipped");
            }
            var names = new ArrayList<String>();
            for (var equipped : view.equipped()) {
                var profession = professions.get(equipped.licenseId());
                String name = profession == null ? equipped.licenseId() : profession.name();
                names.add(name);
                messages.send(player, "professional.entry", "job", name,
                        "grade", ProfessionalGrade.ofCode(equipped.gradeCode()).label(), "xp", equipped.experience(),
                        "slots", profession == null ? 1 : licenses.occupancy(profession.license()));
            }
            if (!names.isEmpty()) {
                messages.send(player, "professional.relinquish-hint");
            }
        }, () -> messages.send(player, "professional.unavailable"));
    }

    /** 첫 입력은 비용·잔액을 보여 주고 30초 안의 {@code 확인}만 결제한다. 연타·중복 확인은 서비스가 한 칸만 결제한다. */
    private void expand(Player player, boolean confirmed, boolean quiet) {
        var id = player.getUniqueId();
        var pending = expansions.get(id);
        if (confirmed && pending != null && pending.until() >= System.currentTimeMillis()) {
            expansions.remove(id);
            tasks.runSelfConnecting(id, () -> licenses.expand(id, pending.extraSlots(), pending.cost(), credits), result -> {
                switch (result.result()) {
                    case EXPANDED -> {
                        plugin.getLogger().info("전문 라이센스 슬롯 확장: player=" + id + ", capacity=" + result.capacity()
                                + ", cost=" + result.cost() + "CD");
                        messages.send(player, "professional.expanded", "capacity", result.capacity(),
                                "cost", result.cost(), "balance", result.balance());
                    }
                    case INSUFFICIENT -> messages.send(player, "professional.expand-insufficient",
                            "cost", result.cost(), "balance", result.balance());
                    case MAXED -> messages.send(player, "professional.expand-max", "capacity", result.capacity());
                    case CHANGED -> messages.send(player, "professional.expand-changed");
                    case HEAD -> messages.send(player, "professional.expand-head", "capacity", result.capacity());
                }
            }, () -> messages.send(player, "professional.unavailable"));
            return;
        }
        tasks.runSelfConnecting(id, () -> licenses.quoteExpansion(id, credits), quote -> {
            if (quote.head()) {
                expansions.remove(id);
                messages.send(player, "professional.expand-head", "capacity", quote.capacity());
                return;
            }
            if (quote.nextCost() < 0) {
                expansions.remove(id);
                messages.send(player, "professional.expand-max", "capacity", quote.capacity());
                return;
            }
            expansions.put(id, new ExpansionPending(quote.extraSlots(), quote.nextCost(),
                    System.currentTimeMillis() + CONFIRM_MILLIS));
            if (quiet) {
                return;   // 슬롯확장 조용히: 확인 대기만 만든다(폰 메뉴가 자체 확인 화면을 띄운다)
            }
            messages.send(player, "professional.confirm-expand", "capacity", quote.capacity(),
                    "next", quote.capacity() + 1, "cost", quote.nextCost(), "balance", quote.balance());
        }, () -> messages.send(player, "professional.unavailable"));
    }

    private Optional<ProfessionConfig> find(String name) {
        return professions.values().stream()
                .filter(p -> p.name().equals(name) || p.license().getId().equalsIgnoreCase(name)).findFirst();
    }
}
