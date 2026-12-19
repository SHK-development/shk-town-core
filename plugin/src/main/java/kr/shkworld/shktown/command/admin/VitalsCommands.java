package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.audit.AdminReason;
import kr.shkworld.shktown.core.vitals.BuffTimers;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.health.HealthService;
import kr.shkworld.shktown.service.vitals.VitalsService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * {@code /shkvitals} 운영진 명령 (POLICIES-POL-089): 능력치 조회·설정, 버프 표시 시험(효과는 요리 개편 OPEN-025 전이라 표시만).
 * {@code health}는 공통 체력(POL-048)이다: 0으로 정하면 기절한다. 접속한 플레이어만 대상이다.
 */
public final class VitalsCommands implements CommandExecutor {
    private final JavaPlugin plugin;
    private final VitalsService vitals;
    /** health.yml을 읽지 못하면 null (체력 조회·설정 안 함) */
    private final HealthService health;
    private final Messages messages;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public VitalsCommands(JavaPlugin plugin, VitalsService vitals, HealthService health, Messages messages,
                          kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.vitals = vitals;
        this.health = health;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkvitals"), "plugin.yml에 없는 명령: shkvitals").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return true;
        }
        Player target = plugin.getServer().getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(messages.get("vitals.admin-offline", "player", args[1]));
            return true;
        }
        var id = target.getUniqueId();
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "get" -> sender.sendMessage(messages.get("vitals.admin-values", "player", target.getName(), "list",
                    healthPart(id) + vitals.vitalIds().stream()
                            .map(vital -> vital + " " + vitals.placeholder(id, vital) + " (" + vitals.placeholder(id, vital + "_state") + ")")
                            .collect(Collectors.joining(", "))));
            case "set" -> set(sender, target, args);
            case "buff" -> buff(sender, target, args);
            case "buffs" -> sender.sendMessage(messages.get("vitals.admin-buffs", "player", target.getName(), "list",
                    vitals.buffs(id).stream()
                            .map(buff -> buff.id() + " " + BuffTimers.clock(buff.secondsLeft(System.currentTimeMillis()))
                                    + (buff.uses() == null ? "" : " " + buff.uses() + "회"))
                            .collect(Collectors.joining(", "))));
            default -> sender.sendMessage(messages.get("vitals.admin-usage"));
        }
        return true;
    }

    private void set(CommandSender sender, Player target, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        double value;
        try {
            value = Double.parseDouble(args[3]);
        } catch (NumberFormatException error) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        if (!Double.isFinite(value)) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        var request = audit.request(sender, "vitals.set", args, 4);
        if (request == null) {
            return;
        }
        var id = target.getUniqueId();
        if (args[2].equals("health") && health != null) {
            String before = health.placeholder(id, "health_current");
            health.set(target, value);
            audit.recordAsync(request.done(id, target.getName(), "health 설정", before,
                    health.placeholder(id, "health_current")));
            sender.sendMessage(messages.get("vitals.admin-set", "player", target.getName(), "vital", "health",
                    "current", health.placeholder(target.getUniqueId(), "health_current")));
            return;
        }
        String before = vitals.placeholder(id, args[2] + "_current");
        if (!vitals.set(target, args[2], value)) {
            sender.sendMessage(messages.get("vitals.admin-not-loaded", "player", target.getName()));
            return;
        }
        audit.recordAsync(request.done(id, target.getName(), args[2] + " 설정", before,
                vitals.placeholder(id, args[2] + "_current")));
        sender.sendMessage(messages.get("vitals.admin-set", "player", target.getName(), "vital", args[2],
                "current", vitals.placeholder(target.getUniqueId(), args[2] + "_current")));
    }

    /** "health 80/100 (normal), " 또는 기절 중 "health 0/100 (fainted 20, 287s), ". 체력 규칙이 꺼져 있으면 빈 값. */
    private String healthPart(java.util.UUID id) {
        if (health == null) {
            return "";
        }
        var state = health.isFainted(id)
                ? "fainted " + health.placeholder(id, "health_faint_current") + ", " + health.placeholder(id, "health_faint_seconds") + "s"
                : vitals.placeholder(id, "health_state");
        return "health " + health.placeholder(id, "health") + " (" + state + "), ";
    }

    private void buff(CommandSender sender, Player target, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        long seconds;
        try {
            seconds = Long.parseLong(args[3]);
        } catch (NumberFormatException error) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        // [횟수]는 선택이고 단위를 붙인다(3회): 숫자로 시작하는 사유를 횟수로 읽지 않는다
        var usesArgument = args.length >= 5 ? AdminReason.unitCount(args[4], "회", "x") : java.util.OptionalLong.empty();
        Integer uses = usesArgument.isPresent() && usesArgument.getAsLong() <= Integer.MAX_VALUE
                ? (int) usesArgument.getAsLong() : null;
        if (seconds < 1 || (usesArgument.isPresent() && (uses == null || uses < 1))) {
            sender.sendMessage(messages.get("vitals.admin-usage"));
            return;
        }
        var request = audit.request(sender, "vitals.buff", args, uses == null ? 4 : 5);
        if (request == null) {
            return;
        }
        if (!vitals.addBuff(target.getUniqueId(), args[2], seconds * 1000, uses)) {
            sender.sendMessage(messages.get("vitals.admin-buff-unknown", "buff", args[2]));
            return;
        }
        audit.recordAsync(request.done(target.getUniqueId(), target.getName(), args[2] + " 버프 " + seconds + "초"
                + (uses == null ? "" : " " + uses + "회"), null, null));
        sender.sendMessage(messages.get("vitals.admin-buff-added", "player", target.getName(), "buff", args[2],
                "seconds", seconds));
    }
}
