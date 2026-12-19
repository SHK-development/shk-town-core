package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.service.license.ProfessionalLicenseService;
import kr.shkworld.shktown.service.profession.Certificates;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * {@code /shkpro} (운영진, 테스트 경로 POLICIES-POL-022): 결제 없이 전문 라이센스 보유·자격증 지급·장착·해제·조회.
 * <ul>
 *   <li>{@code grant <플레이어> <라이센스>}: 보유 기록(성장 기록 유지) + 접속 중이면 자격증 지급. 이미 보유면 바꾸지 않는다.</li>
 *   <li>{@code certificate <플레이어> <라이센스>}: 보유 중이고 미장착일 때만 자격증 재지급 (구매 직후 접속 종료 등).</li>
 *   <li>{@code equip|unequip <플레이어> <라이센스>}: 자격증 없이 바로 장착 / 해제(보유 상실, 성장 유지).</li>
 *   <li>{@code info <플레이어> <라이센스>}</li>
 * </ul>
 */
public final class ProfessionalAdminCommands implements CommandExecutor {
    private final JavaPlugin plugin;
    private final DataSource database;
    private final ProfessionalLicenseService licenses;
    private final ProfessionalProgressRepository progress;
    private final Map<String, ProfessionConfig> professions;
    private final Certificates certificates;
    private final WorkbenchEngine workbench;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public ProfessionalAdminCommands(JavaPlugin plugin, DataSource database, ProfessionalLicenseService licenses,
                                     ProfessionalProgressRepository progress, Map<String, ProfessionConfig> professions,
                                     Certificates certificates, WorkbenchEngine workbench,
                                     kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.database = database;
        this.licenses = licenses;
        this.progress = progress;
        this.professions = professions;
        this.certificates = certificates;
        this.workbench = workbench;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkpro"), "plugin.yml에 없는 명령: shkpro").setExecutor(this);
    }

    private interface Work {
        String run() throws Exception;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("shktown.license.give")) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length < 3) {
            return false;
        }
        var sub = args[0].toLowerCase(java.util.Locale.ROOT);
        if (sub.equals("info") && args.length != 3) {
            return false;
        }
        var profession = professions.get(args[2].toLowerCase(java.util.Locale.ROOT));
        if (profession == null) {
            sender.sendMessage("전문 라이센스 ID가 아닙니다: " + args[2] + " (가능: " + String.join(", ", professions.keySet()) + ")");
            return true;
        }
        var online = plugin.getServer().getPlayerExact(args[1]);
        UUID id;
        if (online != null) {
            id = online.getUniqueId();
        } else {
            var cached = plugin.getServer().getOfflinePlayerIfCached(args[1]);
            if (cached == null) {
                sender.sendMessage("서버에 접속한 적이 없는 플레이어입니다: " + args[1]);
                return true;
            }
            id = cached.getUniqueId();
        }
        var license = profession.license();
        String name = args[1];
        kr.shkworld.shktown.service.audit.AdminAudit.Request request = null;
        if (!sub.equals("info")) {
            request = audit.request(sender, "license.pro-" + sub, args, 3);
            if (request == null) {
                return true;
            }
        }
        var audited = request;
        Work work = switch (sub) {
            case "grant" -> () -> {
                boolean added = JdbcTransaction.run(database, c -> {
                    boolean granted = progress.grant(c, id, license);
                    if (granted) {
                        audit.record(c, audited.done(id, name, license.getId() + " 보유 기록", "미보유", "보유"));
                    }
                    return granted;
                });
                if (!added) {
                    return name + "은(는) 이미 " + license.getId() + "를 보유하고 있습니다. 바꾸지 않았습니다.";
                }
                giveCertificate(id, profession);
                return name + "에게 " + license.getId() + " 보유를 기록했습니다 (접속 중이면 자격증 지급).";
            };
            case "certificate" -> () -> {
                try (var c = database.getConnection()) {
                    var found = progress.find(c, id, license);
                    if (found.isEmpty() || !found.get().owned() || found.get().active()) {
                        return "보유 중이고 장착하지 않은 경우에만 자격증을 다시 줍니다.";
                    }
                }
                giveCertificate(id, profession);
                audit.recordAsync(audited.done(id, name, license.getId() + " 자격증 재지급 (접속 중일 때만)", null, null));
                return name + "에게 " + license.getId() + " 자격증을 지급합니다 (접속 중일 때만).";
            };
            // 장착·해제는 서비스가 자기 트랜잭션을 쓴다: 성공 직후 별도 트랜잭션으로 기록한다 (operations.md 8.2)
            case "equip" -> () -> {
                var result = licenses.equip(id, license);
                if (result.result() == ProfessionalLicenseService.Result.ACTIVATED) {
                    audit.recordAsync(audited.done(id, name, license.getId() + " 장착", "미장착", "장착"));
                }
                return name + ": " + result;
            };
            case "unequip" -> () -> {
                var result = licenses.relinquish(id, license);
                if (result == ProfessionalLicenseService.Result.RELINQUISHED) {
                    audit.recordAsync(audited.done(id, name, license.getId() + " 해제", "장착", "보유 상실 (성장 유지)"));
                }
                if (result == ProfessionalLicenseService.Result.RELINQUISHED) {
                    plugin.getServer().getScheduler().runTask(plugin,
                            () -> workbench.closeProfession(id, license.getId(), StopReason.NO_LICENSE));
                }
                return name + ": " + result;
            };
            case "info" -> () -> {
                try (var c = database.getConnection()) {
                    var usage = licenses.getSlotUsage(id);
                    return progress.find(c, id, license).map(p -> name + " " + license.getId() + ": "
                            + p.grade().label() + " (" + p.grade().code() + "), XP " + p.experience() + ", 보유 " + p.owned()
                            + ", 장착 " + p.active() + ", 슬롯 " + usage.used() + "/" + usage.capacity())
                            .orElse(name + "은(는) " + license.getId() + " 기록이 없습니다.");
                }
            };
            default -> null;
        };
        if (work == null) {
            return false;
        }
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            String message;
            try {
                message = work.run();
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "/shkpro 실패: player=" + id + ", license=" + license.getId(), e);
                message = "처리하지 못했습니다: " + e.getMessage();
            }
            String reply = message;
            if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage(reply));
            }
        });
        return true;
    }

    private void giveCertificate(UUID id, ProfessionConfig profession) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                CustomItems.give(player, certificates.create(profession, id));
                player.saveData();
            }
        });
    }
}
