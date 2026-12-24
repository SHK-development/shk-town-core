package kr.shkworld.shktown.service.parttime;

import kr.shkworld.shktown.listener.parttime.PartTimeShifts;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 폰 알바 현황 앱 (프리미엄 전용, 아르바이트 기획서 라, PM 지시 2026-12-17): 시설·지점·업무·빈자리를 빈자리 먼저 보여 준다.
 * 명령 {@code /알바현황}, 값 {@code %shktown_parttime_access%}(프리미엄인가), {@code %shktown_parttime_count%},
 * {@code %shktown_parttime_vacant_count%}, {@code %shktown_parttime_<n>_id|facility|branch|job|vacant%}.
 * 프리미엄이 아니면 목록 값은 빈 값이다. 내 근무 {@code %shktown_parttime_working%}(true/false),
 * {@code %shktown_parttime_working_place|job|earned%}는 누구나 볼 수 있고, 근무 중이 아니면 빈 값이다.
 */
public final class PartTimeBoard {
    private static final List<String> FIELDS = List.of("id", "facility", "branch", "job", "vacant");

    private final JavaPlugin plugin;
    private final PartTimeShifts shifts;
    private final Predicate<UUID> premium;
    private final Messages messages;

    public PartTimeBoard(JavaPlugin plugin, PartTimeShifts shifts, Predicate<UUID> premium, Messages messages) {
        this.plugin = plugin;
        this.shifts = shifts;
        this.premium = premium;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("알바현황"), "plugin.yml에 없는 명령: 알바현황")
                .setExecutor((sender, command, label, args) -> {
                    if (sender instanceof Player player) {
                        show(player);
                    } else {
                        messages.send(sender, "common.player-only");
                    }
                    return true;
                });
    }

    private void show(Player player) {
        if (!premium.test(player.getUniqueId())) {
            messages.send(player, "parttime.board.premium-only");
            return;
        }
        var board = shifts.board();
        messages.send(player, "parttime.board.header", "vacant",
                board.stream().filter(PartTimeShifts.SeatStatus::vacant).count(), "count", board.size());
        for (var status : board) {
            var seat = status.seat();
            messages.send(player, status.vacant() ? "parttime.board.line-vacant" : "parttime.board.line-busy",
                    "place", place(seat.facility(), seat.branch()),
                    "facility", seat.facility(), "branch", seat.branch(), "job", seat.job());
        }
    }

    /** 시설과 지점을 한 칸 띄워 붙인다. 지점이 없는 좌석(수리 스테이션 등)은 시설만 써서 공백이 두 칸 생기지 않게 한다. */
    static String place(String facility, String branch) {
        return branch == null || branch.isBlank() ? facility : facility + " " + branch;
    }

    /** params 전체 ({@code parttime_...}). 모르는 키는 null. */
    public String placeholder(OfflinePlayer player, String params) {
        var key = params.substring("parttime_".length());
        if (key.equals("working") || key.startsWith("working_")) {
            return working(player.getUniqueId(), key);
        }
        boolean allowed = premium.test(player.getUniqueId());
        if (key.equals("access")) {
            return String.valueOf(allowed);
        }
        if (!allowed) {
            return key.equals("count") || key.equals("vacant_count") || key.matches("\\d+_[a-z]+") ? "" : null;
        }
        var board = shifts.board();
        if (key.equals("count")) {
            return String.valueOf(board.size());
        }
        if (key.equals("vacant_count")) {
            return String.valueOf(board.stream().filter(PartTimeShifts.SeatStatus::vacant).count());
        }
        int split = key.indexOf('_');
        if (split < 0) {
            return null;
        }
        int index;
        try {
            index = Integer.parseInt(key.substring(0, split));
        } catch (NumberFormatException e) {
            return null;
        }
        var field = key.substring(split + 1);
        if (index < 1 || !FIELDS.contains(field)) {
            return null;
        }
        if (index > board.size()) {
            return "";
        }
        var status = board.get(index - 1);
        return switch (field) {
            case "id" -> status.id();
            case "facility" -> status.seat().facility();
            case "branch" -> status.seat().branch();
            case "job" -> status.seat().job();
            default -> String.valueOf(status.vacant());
        };
    }

    private String working(UUID player, String key) {
        var seat = shifts.workingSeat(player);
        return switch (key) {
            case "working" -> String.valueOf(shifts.working(player));
            case "working_place" -> seat.map(at -> place(at.facility(), at.branch())).orElse("");
            case "working_job" -> seat.map(PartTimeShifts.Seat::job).orElse("");
            case "working_earned" -> shifts.working(player) ? String.format(Locale.US, "%,d", shifts.earned(player)) : "";
            default -> null;
        };
    }
}
