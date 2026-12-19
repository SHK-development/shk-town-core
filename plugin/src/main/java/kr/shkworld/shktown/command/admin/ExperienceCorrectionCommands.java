package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * {@code /shkxp normalize [apply]} (콘솔 전용). 현재 급수 상한을 넘은 기존 경험치를 그 급수의 최대 경험치로 보정한다
 * (개발자 확정 2026-12-16: 생활·전문 모두, 다음 급수로 이월하지 않음).
 * <ul>
 *   <li>{@code normalize}: 대상만 보여 준다 (읽기만).</li>
 *   <li>{@code normalize apply}: 한 트랜잭션에서 찾은 값 그대로인 행만 낮추고 행마다 기록을 남긴다. 다시 실행하면 대상이 0이다.</li>
 * </ul>
 * 운영 DB 일괄 변경은 별도 승인 대상이라 서버 시작 시 자동으로 돌리지 않고, 콘솔에서 사람이 실행할 때만 바꾼다.
 */
public final class ExperienceCorrectionCommands implements CommandExecutor {
    public static final String PERMISSION = "shktown.xp.normalize";
    private static final int SHOWN = 20;

    private final JavaPlugin plugin;
    private final DataSource source;
    private final LifeLicenseRepository life;
    private final Supplier<ProfessionalProgressRepository> professional;
    private final kr.shkworld.shktown.service.audit.AdminAudit audit;

    public ExperienceCorrectionCommands(JavaPlugin plugin, DataSource source, LifeLicenseRepository life,
                                        Supplier<ProfessionalProgressRepository> professional,
                                        kr.shkworld.shktown.service.audit.AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.source = source;
        this.life = life;
        this.professional = professional;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("shkxp"), "plugin.yml에 없는 명령: shkxp").setExecutor(this);
    }

    /** 보정 결과. found = 대상 수, changed = 실제로 낮춘 수 (그사이 바뀐 행은 건너뜀). */
    public record Result(List<String> rows, int found, int changed) {}

    /** 보정한 행 하나를 같은 트랜잭션에서 기록한다 (관리 행위 기록, POL-101). */
    @FunctionalInterface
    public interface Corrected {
        void row(java.sql.Connection connection, UUID player, String license, int before, int after)
                throws java.sql.SQLException;
    }

    /** 대상 찾기와 (apply면) 보정. 같은 연결의 한 트랜잭션에서 한다. 테스트에서 직접 부른다. */
    public static Result run(DataSource source, LifeLicenseRepository life, ProfessionalProgressRepository professional,
                             boolean apply) throws java.sql.SQLException {
        return run(source, life, professional, apply, (c, player, license, before, after) -> { });
    }

    public static Result run(DataSource source, LifeLicenseRepository life, ProfessionalProgressRepository professional,
                             boolean apply, Corrected corrected) throws java.sql.SQLException {
        return JdbcTransaction.run(source, connection -> {
            var rows = new ArrayList<String>();
            int changed = 0;
            for (var row : life.findOverLimit(connection)) {
                boolean done = apply && life.clampToLimit(connection, row);
                if (done) {
                    corrected.row(connection, row.player(), row.type().getId(), row.experience(), row.limit());
                }
                changed += done ? 1 : 0;
                rows.add(line(row.player(), row.type().getId(), row.grade() + "급", row.experience(), row.limit(), apply, done));
            }
            if (professional != null) {
                for (var row : professional.findOverLimit(connection)) {
                    boolean done = apply && professional.clampToLimit(connection, row);
                    if (done) {
                        corrected.row(connection, row.player(), row.type().getId(), row.experience(), row.limit());
                    }
                    changed += done ? 1 : 0;
                    rows.add(line(row.player(), row.type().getId(), row.grade().label(), row.experience(), row.limit(),
                            apply, done));
                }
            }
            return new Result(List.copyOf(rows), rows.size(), changed);
        });
    }

    private static String line(UUID player, String license, String grade, int experience, int limit, boolean apply,
                               boolean done) {
        String result = !apply ? "대상" : done ? "보정" : "건너뜀(그사이 변경)";
        return result + " player=" + player + " license=" + license + " grade=" + grade + " " + experience + " → " + limit;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // RCON은 콘솔과 같은 신뢰 수준(서버 운영 경로, QA 지적 2026-12-16). RCON 응답은 명령이 끝날 때까지만 받으므로
        // 비동기 결과는 서버 로그로 확인한다.
        boolean rcon = sender instanceof org.bukkit.command.RemoteConsoleCommandSender;
        if (!(sender instanceof ConsoleCommandSender) && !rcon) {
            sender.sendMessage("콘솔에서만 실행할 수 있습니다.");
            return true;
        }
        if (args.length < 1 || !args[0].equalsIgnoreCase("normalize")
                || (args.length >= 2 && !args[1].equalsIgnoreCase("apply"))) {
            return false;
        }
        boolean apply = args.length >= 2;
        kr.shkworld.shktown.service.audit.AdminAudit.Request request = null;
        if (apply) {
            request = audit.request(sender, "xp.normalize", args, 2);
            if (request == null) {
                return true;
            }
        }
        var audited = request;
        var professionalRepository = professional.get();
        if (rcon) {
            sender.sendMessage("경험치 상한 " + (apply ? "보정" : "확인") + "을 시작했습니다. 결과는 서버 로그에 남습니다.");
        }
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            try {
                var result = run(source, life, professionalRepository, apply,
                        (c, player, license, before, after) -> audit.record(c, audited.done(player, player.toString(),
                                license + " 경험치 상한 보정", String.valueOf(before), String.valueOf(after))));
                var logger = plugin.getLogger();
                if (apply) {
                    result.rows().forEach(row -> logger.info("경험치 상한 보정: " + row + " by=" + sender.getName()));
                } else if (rcon) {
                    result.rows().forEach(row -> logger.info("경험치 상한 확인: " + row));
                }
                logger.info("경험치 상한 " + (apply ? "보정" : "확인") + " 끝: 대상 " + result.found() + "건, 보정 "
                        + result.changed() + "건 by=" + sender.getName()
                        + (professionalRepository == null ? " (전문 직업 꺼짐, 전문 경험치 미확인)" : ""));
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    result.rows().stream().limit(SHOWN).forEach(sender::sendMessage);
                    if (result.found() > SHOWN) {
                        sender.sendMessage("... 외 " + (result.found() - SHOWN) + "건"
                                + (apply ? " (전체는 서버 로그)" : ""));
                    }
                    sender.sendMessage(apply
                            ? "경험치 상한 보정: 대상 " + result.found() + "건, 보정 " + result.changed() + "건."
                            : "상한을 넘은 경험치 " + result.found() + "건 (변경 없음). 보정하려면 /shkxp normalize apply <사유>");
                    if (professionalRepository == null) {
                        sender.sendMessage("전문 직업이 켜져 있지 않아 전문 경험치는 확인하지 않았습니다.");
                    }
                });
            } catch (Exception error) {
                plugin.getLogger().log(Level.WARNING, "경험치 상한 보정 실패 (변경 없음, 롤백)", error);
                plugin.getServer().getScheduler().runTask(plugin,
                        () -> sender.sendMessage("경험치 상한 보정에 실패했습니다. 아무것도 바뀌지 않았습니다."));
            }
        });
        return true;
    }
}
