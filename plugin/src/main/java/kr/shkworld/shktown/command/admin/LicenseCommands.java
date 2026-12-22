package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.license.ExperienceEdit;
import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.service.license.LifeLicenseGrant;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 생활 라이센스 관리 (운영진, 사유 필수 POL-101).
 * <ul>
 *   <li>{@code /shklicense give <플레이어> <라이센스ID> <사유...>} (POLICIES-POL-022): 농사·도축처럼 튜토리얼로 지급하지 않는
 *       생활 라이센스를 정상 취득(NPC)이 구현되기 전까지 주는 용도다. 9급·0 XP로 지급하고 이미 있으면 바꾸지 않는다.</li>
 *   <li>{@code /shklicense grade <플레이어> <라이센스ID> <등급 1~9> <사유...>}: 오류 복구용 등급 설정. 경험치는 승급처럼 0이 된다.
 *       라이센스가 없으면 바꾸지 않는다. GM 화면(T-CORE-037)도 이 명령을 부른다.</li>
 *   <li>{@code /shklicense xp <플레이어> <라이센스ID> <값|+값|-값> <사유...>}: 등급은 두고 경험치만 정하거나 더하고 뺀다
 *       ({@link ExperienceEdit}).</li>
 *   <li>{@code /shklicense revoke <플레이어> <라이센스ID> <사유...>}: 회수. 성장 기록도 지우며 이전 등급·경험치는 관리 기록에 남는다.</li>
 *   <li>{@code /shklicense info <플레이어>}: 보유한 생활 라이센스의 등급·경험치.</li>
 * </ul>
 */
public final class LicenseCommands implements CommandExecutor {
    private final JavaPlugin plugin;
    private final DataSource source;
    private final LifeLicenseGrant grants;
    private final LifeLicenseRepository licenses;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public LicenseCommands(JavaPlugin plugin, DataSource source, LifeLicenseGrant grants, LifeLicenseRepository licenses,
                           kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.plugin = plugin;
        this.source = source;
        this.grants = grants;
        this.licenses = licenses;
        this.audit = audit;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shklicense"), "plugin.yml에 없는 명령: shklicense").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("shktown.license.give")) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        var sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        boolean complete = switch (sub) {
            case "info" -> args.length == 2;
            case "give", "revoke" -> args.length >= 3;
            case "grade", "xp" -> args.length >= 4;
            default -> false;
        };
        if (!complete) {
            return false;
        }
        var type = sub.equals("info") ? null : life(args[2]);
        if (type == null && !sub.equals("info")) {
            sender.sendMessage("생활 라이센스 ID가 아닙니다: " + args[2]);
            return true;
        }
        var target = plugin.getServer().getPlayerExact(args[1]);
        UUID id;
        if (target != null) {
            id = target.getUniqueId();
        } else {
            var cached = plugin.getServer().getOfflinePlayerIfCached(args[1]);
            if (cached == null) {
                sender.sendMessage("서버에 접속한 적이 없는 플레이어입니다: " + args[1]);
                return true;
            }
            id = cached.getUniqueId();
        }
        String name = args[1];
        switch (sub) {
            case "info" -> info(sender, id, name);
            case "grade" -> grade(sender, id, name, type, args);
            case "xp" -> experience(sender, id, name, type, args);
            case "revoke" -> revoke(sender, id, name, type, args);
            default -> give(sender, id, name, type, args);
        }
        return true;
    }

    private void give(CommandSender sender, UUID id, String name, LicenseType type, String[] args) {
        var request = audit.request(sender, "license.give", args, 3);
        if (request == null) {
            return;
        }
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            String message;
            try (var connection = source.getConnection()) {
                var result = grants.grant(connection, id, type, c -> audit.record(c, request.done(id, name,
                        type.getId() + " 라이센스 지급", "없음", LifeLicenseGrant.INITIAL_GRADE + "급")));
                message = result == LifeLicenseGrant.Result.GRANTED
                        ? name + "에게 " + type.getId() + " 라이센스(9급)를 지급했습니다."
                        : name + "은(는) 이미 " + type.getId() + " 라이센스가 있습니다. 바꾸지 않았습니다.";
            } catch (Exception error) {
                plugin.getLogger().log(Level.WARNING, "라이센스 지급 실패: player=" + id + ", license=" + type.getId(), error);
                message = "라이센스를 지급하지 못했습니다. 아무것도 바뀌지 않았습니다.";
            }
            reply(sender, message, id, type);
        });
    }

    private void info(CommandSender sender, UUID id, String name) {
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            var message = new StringBuilder(name + "의 생활 라이센스:");
            try (var connection = source.getConnection()) {
                boolean any = false;
                for (var type : LicenseType.values()) {
                    var progress = type.getCategory() == LicenseCategory.LIFE
                            ? licenses.findProgress(connection, id, type) : java.util.Optional.<LifeLicenseRepository.Progress>empty();
                    if (progress.isEmpty()) {
                        continue;
                    }
                    any = true;
                    int limit = licenses.experienceLimit(type, progress.get().grade());
                    message.append("\n- ").append(type.getId()).append(' ').append(progress.get().grade()).append("급, 경험치 ")
                            .append(progress.get().experience()).append(limit < 0 ? "" : " / " + limit);
                }
                if (!any) {
                    message.append(" 없음");
                }
            } catch (Exception error) {
                plugin.getLogger().log(Level.WARNING, "라이센스 조회 실패: player=" + id, error);
                message = new StringBuilder("라이센스를 조회하지 못했습니다.");
            }
            reply(sender, message.toString(), null, null);
        });
    }

    private void experience(CommandSender sender, UUID id, String name, LicenseType type, String[] args) {
        var edit = ExperienceEdit.parse(args[3]).orElse(null);
        if (edit == null) {
            sender.sendMessage("경험치는 정할 값(500) 또는 더하고 뺄 값(+500, -500)이어야 합니다: " + args[3]);
            return;
        }
        var request = audit.request(sender, "license.xp", args, 4);
        if (request == null) {
            return;
        }
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            String message;
            boolean changed = false;
            try {
                var change = JdbcTransaction.run(source, c -> {
                    var result = licenses.editExperience(c, id, type, edit);
                    if (result.isPresent()) {
                        audit.record(c, request.done(id, name, type.getId() + " 경험치 조정",
                                String.valueOf(result.get().before()), String.valueOf(result.get().after())));
                    }
                    return result;
                });
                changed = change.isPresent();
                message = changed ? name + "의 " + type.getId() + " " + change.get().text()
                        : name + "은(는) " + type.getId() + " 라이센스가 없습니다. 바꾸지 않았습니다.";
            } catch (Exception error) {
                plugin.getLogger().log(Level.WARNING, "경험치 조정 실패: player=" + id + ", license=" + type.getId(), error);
                message = "경험치를 바꾸지 못했습니다. 아무것도 바뀌지 않았습니다.";
            }
            refresh(sender, message, changed ? id : null, type);
        });
    }

    private void revoke(CommandSender sender, UUID id, String name, LicenseType type, String[] args) {
        var request = audit.request(sender, "license.revoke", args, 3);
        if (request == null) {
            return;
        }
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            String message;
            boolean changed = false;
            try {
                var before = JdbcTransaction.run(source, c -> {
                    var previous = licenses.revoke(c, id, type);
                    if (previous.isPresent()) {
                        audit.record(c, request.done(id, name, type.getId() + " 라이센스 회수",
                                previous.get().grade() + "급 (" + previous.get().experience() + ")", "없음"));
                    }
                    return previous;
                });
                changed = before.isPresent();
                message = changed ? name + "의 " + type.getId() + " 라이센스를 회수했습니다. (이전 " + before.get().grade()
                        + "급, 경험치 " + before.get().experience() + ". 되돌리려면 give → grade → xp)"
                        : name + "은(는) " + type.getId() + " 라이센스가 없습니다. 바꾸지 않았습니다.";
            } catch (Exception error) {
                plugin.getLogger().log(Level.WARNING, "라이센스 회수 실패: player=" + id + ", license=" + type.getId(), error);
                message = "라이센스를 회수하지 못했습니다. 아무것도 바뀌지 않았습니다.";
            }
            refresh(sender, message, changed ? id : null, type);
        });
    }

    private void grade(CommandSender sender, UUID id, String name, LicenseType type, String[] args) {
        int grade;
        try {
            grade = Integer.parseInt(args[3]);
        } catch (NumberFormatException e) {
            grade = -1;
        }
        if (grade < 1 || grade > LifeLicenseGrant.INITIAL_GRADE) {
            sender.sendMessage("등급은 1~" + LifeLicenseGrant.INITIAL_GRADE + " 정수여야 합니다: " + args[3]);
            return;
        }
        var request = audit.request(sender, "license.grade", args, 4);
        if (request == null) {
            return;
        }
        int target = grade;
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            String message;
            boolean changed = false;
            try {
                var before = JdbcTransaction.run(source, c -> {
                    var previous = licenses.setGrade(c, id, type, target, 0);
                    if (previous.isPresent()) {
                        audit.record(c, request.done(id, name, type.getId() + " 등급 설정",
                                previous.get().grade() + "급 (" + previous.get().experience() + ")", target + "급 (0)"));
                    }
                    return previous;
                });
                changed = before.isPresent();
                message = changed ? name + "의 " + type.getId() + " 라이센스를 " + target + "급으로 정했습니다. (이전 "
                        + before.get().grade() + "급, 경험치 0으로 초기화)"
                        : name + "은(는) " + type.getId() + " 라이센스가 없습니다. 바꾸지 않았습니다.";
            } catch (Exception error) {
                plugin.getLogger().log(Level.WARNING, "라이센스 등급 설정 실패: player=" + id + ", license=" + type.getId(), error);
                message = "등급을 정하지 못했습니다. 아무것도 바뀌지 않았습니다.";
            }
            reply(sender, message, changed ? id : null, type);
        });
    }

    /** 메인 스레드에서 결과를 알리고, 바뀌었으면(id가 있으면) 등급 캐시를 다시 읽힌다. */
    private void reply(CommandSender sender, String message, UUID changed, LicenseType type) {
        reply(sender, message, changed, type, true);
    }

    /** 경험치 조정·회수: 캐시만 다시 읽히고 알파 기록에는 취득으로 남기지 않는다. */
    private void refresh(CommandSender sender, String message, UUID changed, LicenseType type) {
        reply(sender, message, changed, type, false);
    }

    private void reply(CommandSender sender, String message, UUID changed, LicenseType type, boolean gradeSet) {
        if (!plugin.isEnabled()) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            sender.sendMessage(message);
            if (changed != null) {
                // 등급을 캐시하는 직업(낚시 등)이 다음 조작 전에 새 등급을 알도록 알린다 (CORE-08).
                plugin.getServer().getPluginManager().callEvent(
                        new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(changed, type, false, gradeSet));
            }
        });
    }

    private static LicenseType life(String raw) {
        for (var type : LicenseType.values()) {
            if (type.getCategory() == LicenseCategory.LIFE && type.getId().equals(raw.toLowerCase(Locale.ROOT))) {
                return type;
            }
        }
        return null;
    }
}
