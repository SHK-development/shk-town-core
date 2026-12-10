package kr.shkworld.shktown.command.profession;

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
 * {@code /전문라이센스} 장비창 (임시, 명령): 슬롯 사용량·장착 목록, {@code 해제 <이름>} → {@code 해제 <이름> 확인}.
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
    private final Map<UUID, Pending> confirmations = new HashMap<>();

    private record Pending(String license, long until) {}

    public ProfessionalLicenseCommands(JavaPlugin plugin, ProfessionalLicenseService licenses,
                                       Map<String, ProfessionConfig> professions, WorkbenchEngine workbench,
                                       PlayerTasks tasks, ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.licenses = licenses;
        this.professions = professions;
        this.workbench = workbench;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("전문라이센스"), "plugin.yml에 없는 명령: 전문라이센스").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return true;
        }
        if (!gate.accepting()) {
            player.sendMessage(ServiceGate.REFUSAL);
            return true;
        }
        if (tasks.busy(player.getUniqueId())) {
            player.sendMessage(messages.get("common.busy"));
            return true;
        }
        if (args.length == 0) {
            list(player);
            return true;
        }
        if (!args[0].equals("해제") || args.length < 2 || args.length > 3) {
            player.sendMessage(messages.get("professional.usage"));
            return true;
        }
        var profession = find(args[1]);
        if (profession.isEmpty()) {
            player.sendMessage(messages.get("professional.unknown", "name", args[1]));
            return true;
        }
        var id = player.getUniqueId();
        var license = profession.get().license();
        boolean confirmed = args.length == 3 && args[2].equals("확인");
        var pending = confirmations.get(id);
        if (!confirmed || pending == null || !pending.license().equals(license.getId())
                || pending.until() < System.currentTimeMillis()) {
            confirmations.put(id, new Pending(license.getId(), System.currentTimeMillis() + CONFIRM_MILLIS));
            player.sendMessage(messages.get("professional.confirm-relinquish", "job", profession.get().name()));
            return true;
        }
        confirmations.remove(id);
        tasks.run(player, c -> licenses.relinquish(id, license), result -> {
            if (result == ProfessionalLicenseService.Result.RELINQUISHED) {
                workbench.closeProfession(id, license.getId(), StopReason.NO_LICENSE);
                plugin.getLogger().info("전문 라이센스 해제: player=" + id + ", license=" + license.getId());
                player.sendMessage(messages.get("professional.relinquished", "job", profession.get().name()));
            } else {
                player.sendMessage(messages.get("professional.not-equipped", "job", profession.get().name()));
            }
        }, () -> player.sendMessage(messages.get("professional.unavailable")));
        return true;
    }

    private void list(Player player) {
        var id = player.getUniqueId();
        record View(ProfessionalLicenseService.SlotUsage usage, List<ProfessionalLicenseService.EquippedLicense> equipped) {}
        tasks.run(player, c -> new View(licenses.getSlotUsage(id), licenses.getEquippedLicenses(id)), view -> {
            player.sendMessage(messages.get("professional.slots", "used", view.usage().used(),
                    "capacity", view.usage().capacity()));
            if (view.equipped().isEmpty()) {
                player.sendMessage(messages.get("professional.none-equipped"));
            }
            var names = new ArrayList<String>();
            for (var equipped : view.equipped()) {
                var profession = professions.get(equipped.licenseId());
                String name = profession == null ? equipped.licenseId() : profession.name();
                names.add(name);
                player.sendMessage(messages.get("professional.entry", "job", name,
                        "grade", ProfessionalGrade.ofCode(equipped.gradeCode()).label(), "xp", equipped.experience(),
                        "slots", profession == null ? 1 : licenses.occupancy(profession.license())));
            }
            if (!names.isEmpty()) {
                player.sendMessage(messages.get("professional.relinquish-hint"));
            }
        }, () -> player.sendMessage(messages.get("professional.unavailable")));
    }

    private Optional<ProfessionConfig> find(String name) {
        return professions.values().stream()
                .filter(p -> p.name().equals(name) || p.license().getId().equalsIgnoreCase(name)).findFirst();
    }
}
