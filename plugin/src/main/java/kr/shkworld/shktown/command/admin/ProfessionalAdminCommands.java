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

    public ProfessionalAdminCommands(JavaPlugin plugin, DataSource database, ProfessionalLicenseService licenses,
                                     ProfessionalProgressRepository progress, Map<String, ProfessionConfig> professions,
                                     Certificates certificates, WorkbenchEngine workbench) {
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
        if (args.length != 3) {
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
        Work work = switch (args[0].toLowerCase(java.util.Locale.ROOT)) {
            case "grant" -> () -> {
                boolean added = JdbcTransaction.run(database, c -> progress.grant(c, id, license));
                if (!added) {
                    return name + "은(는) 이미 " + license.getId() + "를 보유하고 있습니다. 바꾸지 않았습니다.";
                }
                plugin.getLogger().info("운영진 전문 라이센스 지급: player=" + id + ", license=" + license.getId()
                        + ", by=" + sender.getName());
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
                return name + "에게 " + license.getId() + " 자격증을 지급합니다 (접속 중일 때만).";
            };
            case "equip" -> () -> name + ": " + licenses.equip(id, license);
            case "unequip" -> () -> {
                var result = licenses.relinquish(id, license);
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
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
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
