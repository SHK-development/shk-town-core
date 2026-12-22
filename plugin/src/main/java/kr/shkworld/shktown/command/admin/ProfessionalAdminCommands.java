package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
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
 *   <li>{@code grade <플레이어> <라이센스> <등급> <사유...>}: 오류 복구·시험용 등급 설정 ({@code /shklicense grade}의 전문 라이센스판).
 *       등급은 코드({@code pre_grade_2}) 또는 이름({@code 준2급}). 경험치는 승급처럼 0이 된다. 성장 기록이 있을 때만 바꾼다.</li>
 *   <li>{@code xp <플레이어> <라이센스> <값|+값|-값>}: 등급은 두고 경험치만 정하거나 더하고 뺀다. 장착하지 않아도 된다.</li>
 *   <li>{@code revoke <플레이어> <라이센스>}: 장착 여부와 관계없이 보유를 거둔다. 성장 기록은 남는다 (unequip은 장착 중일 때만).</li>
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
        if ((sub.equals("grade") || sub.equals("xp")) && args.length < 4) {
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
        ProfessionalGrade newGrade = null;
        if (sub.equals("grade")) {
            newGrade = ProfessionalGrade.parse(args[3]).orElse(null);
            if (newGrade == null) {
                sender.sendMessage("등급은 " + java.util.Arrays.stream(ProfessionalGrade.values())
                        .map(g -> g.label() + "(" + g.code() + ")").collect(java.util.stream.Collectors.joining(", "))
                        + " 중 하나여야 합니다: " + args[3]);
                return true;
            }
        }
        var grade = newGrade;
        var edit = sub.equals("xp") ? kr.shkworld.shktown.core.license.ExperienceEdit.parse(args[3]).orElse(null) : null;
        if (sub.equals("xp") && edit == null) {
            sender.sendMessage("경험치는 정할 값(500) 또는 더하고 뺄 값(+500, -500)이어야 합니다: " + args[3]);
            return true;
        }
        kr.shkworld.shktown.service.audit.AdminAudit.Request request = null;
        if (!sub.equals("info")) {
            request = audit.request(sender, "license.pro-" + sub, args, sub.equals("grade") || sub.equals("xp") ? 4 : 3);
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
                statusChanged(id, license);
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
                    statusChanged(id, license);
                }
                return name + ": " + result;
            };
            case "unequip" -> () -> name + ": " + unequip(id, name, license, audited);
            case "revoke" -> () -> {
                if (unequip(id, name, license, audited) == ProfessionalLicenseService.Result.RELINQUISHED) {
                    return name + "의 " + license.getId() + " 라이센스를 해제하고 회수했습니다. (성장 기록은 남습니다)";
                }
                boolean revoked = JdbcTransaction.run(database, c -> {
                    boolean removed = progress.revokeUnequipped(c, id, license);
                    if (removed) {
                        audit.record(c, audited.done(id, name, license.getId() + " 회수", "보유", "보유 상실 (성장 유지)"));
                    }
                    return removed;
                });
                if (!revoked) {
                    return name + "은(는) " + license.getId() + "를 보유하고 있지 않습니다. 바꾸지 않았습니다.";
                }
                statusChanged(id, license);
                return name + "의 " + license.getId() + " 라이센스를 회수했습니다. (성장 기록은 남습니다)";
            };
            case "xp" -> () -> {
                var change = JdbcTransaction.run(database, c -> {
                    var result = progress.editExperience(c, id, license, edit);
                    if (result.isPresent()) {
                        audit.record(c, audited.done(id, name, license.getId() + " 경험치 조정",
                                String.valueOf(result.get().before()), String.valueOf(result.get().after())));
                    }
                    return result;
                });
                if (change.isEmpty()) {
                    return name + "은(는) " + license.getId() + " 성장 기록이 없습니다. 바꾸지 않았습니다. (먼저 /shkpro grant)";
                }
                statusChanged(id, license);
                return name + "의 " + license.getId() + " " + change.get().text();
            };
            case "grade" -> () -> {
                var before = JdbcTransaction.run(database, c -> {
                    var previous = progress.setGrade(c, id, license, grade);
                    if (previous.isPresent()) {
                        audit.record(c, audited.done(id, name, license.getId() + " 등급 설정",
                                previous.get().grade().label() + " (" + previous.get().experience() + ")",
                                grade.label() + " (0)"));
                    }
                    return previous;
                });
                if (before.isEmpty()) {
                    return name + "은(는) " + license.getId() + " 성장 기록이 없습니다. 바꾸지 않았습니다. (먼저 /shkpro grant)";
                }
                plugin.getServer().getScheduler().runTask(plugin, () -> plugin.getServer().getPluginManager().callEvent(
                        new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(id, license, false)));
                return name + "의 " + license.getId() + " 등급을 " + grade.label() + "로 정했습니다. (이전 "
                        + before.get().grade().label() + ", 경험치 0으로 초기화)";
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

    /** 장착 중이면 해제한다(보유 상실, 성장 유지). 해제했을 때만 기록하고 열린 작업대를 닫는다. */
    private ProfessionalLicenseService.Result unequip(UUID id, String name, kr.shkworld.shktown.core.license.LicenseType license,
                                                      kr.shkworld.shktown.service.audit.AdminAudit.Request audited)
            throws java.sql.SQLException {
        var result = licenses.relinquish(id, license);
        if (result == ProfessionalLicenseService.Result.RELINQUISHED) {
            audit.recordAsync(audited.done(id, name, license.getId() + " 해제", "장착", "보유 상실 (성장 유지)"));
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> workbench.closeProfession(id, license.getId(), StopReason.NO_LICENSE));
            statusChanged(id, license);
        }
        return result;
    }

    /**
     * 보유·장착이 바뀐 직후 수첩·메뉴 캐시를 바로 다시 읽게 한다. 없으면 만료 뒤 첫 표시가 이전 값("none")이다
     * (QA d9ce95ad 관찰 2026-12-21). 캐시 갱신용이라 changed=false로 알파 license 기록을 더하지 않는다. 장착·해제는 등급이
     * 바뀌지 않고, 지급도 플레이어 취득이 아니다. 등급을 정하는 관리 명령(grade·setgrade)이 :new로 남는 것은 alpha-data.md의
     * 합의된 동작이며, 운영 변경은 admin_actions로 구분한다.
     */
    private void statusChanged(UUID id, kr.shkworld.shktown.core.license.LicenseType license) {
        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.getServer().getPluginManager().callEvent(
                new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(id, license, false, false)));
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
