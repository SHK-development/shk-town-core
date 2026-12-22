package kr.shkworld.shktown.command.civil;

import kr.shkworld.shktown.core.cityhall.Arrival;
import kr.shkworld.shktown.core.cityhall.WeeklyArrivals;
import kr.shkworld.shktown.core.time.DurationText;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.cityhall.ArrivalStorage;
import kr.shkworld.shktown.service.civil.CivilService;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * {@code /시청 주간 기록 [지난주]} (시청 기획서 2.바, T-CORE-041): 한 주의 심화 튜토리얼 이동 총건수·사유별 건수·직원별 안내
 * 지연을 명령을 쓴 사람에게만 보인다. 시청장·1급 시청관리관(config.yml {@code cityhall.weekly.viewer-ranks})과
 * 운영진({@value CivilCommands#ADMIN}, 기획서의 대통령·관리자를 대신 [임시])만 쓸 수 있고 콘솔도 쓸 수 있다.
 * 디스코드 게시는 시청장·관리관이 직접 한다(자동 게시는 기획서 선택 사항, 구현하지 않음).
 */
public final class CityHallWeeklyCommand implements CommandExecutor {
    /** 콘솔 조회의 작업 키. */
    private static final UUID CONSOLE = new UUID(0L, 0L);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("M/d");

    private final JavaPlugin plugin;
    private final Messages messages;
    private final CivilService civil;
    private final ArrivalStorage storage;
    private final PlayerTasks tasks;
    private final java.util.function.LongSupplier waitSeconds;
    private View view;

    /**
     * 볼 사람과 주 경계 (config.yml {@code cityhall.weekly}).
     *
     * @param agency      시청 기관 ID
     * @param viewerRanks 볼 수 있는 시청 직급 코드
     */
    public record View(String agency, Set<String> viewerRanks, ZoneId zone) {
        public View {
            viewerRanks = Set.copyOf(viewerRanks);
        }

        public static View parse(ConfigurationSection config) {
            var ranks = config.isList("cityhall.weekly.viewer-ranks")
                    ? Set.copyOf(config.getStringList("cityhall.weekly.viewer-ranks")) : Set.of("mayor", "manager");
            return new View(config.getString("cityhall.weekly.agency", "cityhall"), ranks,
                    ZoneId.of(config.getString("cityhall.weekly.zone", "Asia/Seoul")));
        }
    }

    /**
     * @param waitSeconds 사유 "대기 시간 경과"에 보일 초. 보여 줄 때마다 부른다 (cityhall.arrival.wait-seconds에 time.yml 배율을 곱한 값)
     */
    public CityHallWeeklyCommand(JavaPlugin plugin, Messages messages, CivilService civil, ArrivalStorage storage,
                                 PlayerTasks tasks, View view, java.util.function.LongSupplier waitSeconds) {
        this.plugin = plugin;
        this.messages = messages;
        this.civil = civil;
        this.storage = storage;
        this.tasks = tasks;
        this.view = view;
        this.waitSeconds = waitSeconds;
    }

    /** 메인 스레드. */
    public void reload(View next) {
        view = next;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("시청"), "plugin.yml에 없는 명령: 시청").setExecutor(this);
    }

    /** 시청 직원이면 직급이 {@code viewerRanks}에 있어야 하고, 운영진은 직급과 관계없다. */
    static boolean canView(boolean admin, String agencyId, String rankCode, String agency, Set<String> viewerRanks) {
        return admin || (agency.equals(agencyId) && viewerRanks.contains(rankCode));
    }

    /** @return 몇 주 전인지 (0 이번 주, 1 지난주). 잘못된 사용이면 -1 */
    static int weeksAgo(String[] args) {
        if (args.length < 2 || !args[0].equals("주간") || !args[1].equals("기록")) {
            return -1;
        }
        if (args.length == 2) {
            return 0;
        }
        return args.length == 3 && args[2].equals("지난주") ? 1 : -1;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        int weeksAgo = weeksAgo(args);
        if (weeksAgo < 0) {
            messages.send(sender, "cityhall.weekly-usage");
            return true;
        }
        UUID key = CONSOLE;
        if (sender instanceof Player player) {
            key = player.getUniqueId();
            var session = civil.session(key);
            if (!canView(player.hasPermission(CivilCommands.ADMIN), session.map(s -> s.agency().id()).orElse(""),
                    session.map(s -> s.rank().code()).orElse(""), view.agency(), view.viewerRanks())) {
                messages.send(player, "cityhall.weekly-denied");
                return true;
            }
            if (tasks.busy(key)) {
                messages.send(player, "common.busy");
                return true;
            }
        }
        var week = WeeklyArrivals.Week.of(System.currentTimeMillis(), weeksAgo, view.zone());
        tasks.run(key, c -> storage.weekly(c, week), report -> show(sender, week, report),
                () -> messages.send(sender, "cityhall.weekly-failed"));
        return true;
    }

    private void show(CommandSender sender, WeeklyArrivals.Week week, WeeklyArrivals.Report report) {
        if (sender instanceof Player player && !player.isOnline()) {
            return;
        }
        messages.send(sender, "cityhall.weekly-header",
                "from", DATE.format(week.start()), "to", DATE.format(week.end()));
        messages.send(sender, "cityhall.weekly-total", "count", report.total());
        long wait = waitSeconds.getAsLong();
        for (var reason : Arrival.AdvanceReason.values()) {
            messages.send(sender, "cityhall.weekly-reason",
                    "reason", messages.get("cityhall.weekly-reason-" + reason.key(),
                            "minutes", Math.max(1, (wait + 59) / 60), "time", DurationText.ofSeconds(wait)),
                    "count", report.byReason().get(reason));
        }
        messages.send(sender, "cityhall.weekly-delays-header");
        if (report.delays().isEmpty()) {
            messages.send(sender, "cityhall.weekly-delays-none");
        }
        for (var delay : report.delays()) {
            messages.send(sender, "cityhall.weekly-delay", "name", delay.name(), "count", delay.count());
        }
    }
}
