package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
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
 * {@code /shklicense give <플레이어> <라이센스ID>} (운영진, 테스트 경로, POLICIES-POL-022). 농사·도축처럼 튜토리얼로
 * 지급하지 않는 생활 라이센스를 정상 취득(NPC)이 구현되기 전까지 테스트 서버에서 주는 용도다. 9급·0 XP로 지급하고
 * 이미 있으면 바꾸지 않는다.
 */
public final class LicenseCommands implements CommandExecutor {
    private final JavaPlugin plugin;
    private final DataSource source;
    private final LifeLicenseGrant grants;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public LicenseCommands(JavaPlugin plugin, DataSource source, LifeLicenseGrant grants,
                           kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.plugin = plugin;
        this.source = source;
        this.grants = grants;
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
        if (args.length < 3 || !args[0].equalsIgnoreCase("give")) {
            return false;
        }
        var type = life(args[2]);
        if (type == null) {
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
        var request = audit.request(sender, "license.give", args, 3);
        if (request == null) {
            return true;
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
            String finalMessage = message;
            if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage(finalMessage);
                    // 등급을 캐시하는 직업(낚시 등)이 다음 조작 전에 새 라이센스를 알도록 알린다 (CORE-08).
                    plugin.getServer().getPluginManager().callEvent(
                            new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(id, type, false));
                });
            }
        });
        return true;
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
