package kr.shkworld.shktown.listener.cityhall;

import kr.shkworld.shktown.core.cityhall.Arrival;
import kr.shkworld.shktown.core.cityhall.DutyWatch;
import kr.shkworld.shktown.event.TutorialCompletedEvent;
import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.time.DurationText;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.cityhall.ArrivalStorage;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 신규 시민 전입 (cityhall.md CITYHALL-REQ-002·003, AC-002~004, POLICIES-POL-023·081). 튜토리얼을 마치면 시청 대기 위치로
 * 옮겨 "대기"가 되고, 근무 중인 시청 공무원이 {@code /공무 안내 <이름>}으로 풀어 준다. 대기 5분이 지나거나(접속하지 않은
 * 시간 포함) 근무 중인 시청 공무원이 0명이 되면 "심화"로 보낸다. 판정은 접속 중인 대기 시민마다 {@code check-ticks}마다 한다.
 *
 * <p>상태와 시작 시각은 DB(cityhall_arrivals)에 있고, 여기 메모리에는 접속 중인 대기 시민만 둔다. 대기 → 끝 상태 전환은
 * DB의 조건부 UPDATE가 한 번만 성공시키므로 안내와 심화가 겹쳐도 하나만 일어난다.
 *
 * <p>심화 튜토리얼 본편은 아직 없다(개발자 결정 대기, 임시값): 심화 위치로 옮기고 안내 문구와 {@code advanced-commands}를
 * 실행하는 데까지만 한다. 심화 전달(이동·안내·훅)은 DB "전달 대기"로 남겨, 기록 직후 시민이 나가거나 서버가 꺼져도 다음 접속 때
 * 한다(QA 권장 2026-12-17). 전달한 뒤 대기를 지우기 전에 서버가 꺼지면 다음 접속 때 한 번 더 전달될 수 있다(최소 한 번).
 * 안내 완료의 후속 명령은 오프라인이어도 이름으로 바로 실행하므로 전달 대기를 두지 않는다.
 *
 * <p>주간 안내 기록(시청 기획서 2.바, T-CORE-041): 심화로 바꾸는 트랜잭션에서 이유와, 대기 시간 경과라면 대기 시작부터
 * 쉬지 않고 근무한 직원({@link DutyWatch})을 함께 남긴다. 근무 관찰은 대기 시민이 없어도 {@code check-ticks}마다 한다.
 */
public final class CityHallArrivals implements Listener {
    /**
     * @param waitingLocation 대기 위치(시청). null이면 옮기지 않고 안내만 한다
     * @param advancedLocation 심화 위치. null이면 옮기지 않는다
     * @param advancedCommands 심화로 보낼 때 콘솔로 실행할 명령({player} 치환). 심화 튜토리얼 연결 훅
     * @param advancedCommandDelayTicks 심화 이동·안내 뒤 명령까지 기다릴 틱(0이면 바로). 안내 화면을 이동 직후나
     *                                  접속 직후(리소스 팩 적용 중)에 열지 않으려는 것이다. 기다리는 사이 나가면 명령을 하지 않는다
     * @param guidedCommands 안내를 마쳤을 때 콘솔로 실행할 명령({player}, {staff} 치환)
     */
    public record Settings(boolean enabled, long waitMillis, long checkTicks, Location waitingLocation,
                           Location advancedLocation, List<String> advancedCommands, long advancedCommandDelayTicks,
                           List<String> guidedCommands) {
        public Settings {
            advancedCommands = List.copyOf(advancedCommands);
            guidedCommands = List.copyOf(guidedCommands);
            if (waitMillis <= 0 || checkTicks <= 0) {
                throw new IllegalArgumentException("wait-seconds와 check-ticks는 양수여야 합니다");
            }
            if (advancedCommandDelayTicks < 0) {
                throw new IllegalArgumentException("advanced-commands-delay-ticks는 0 이상이어야 합니다");
            }
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private Settings settings;
    private final ArrivalStorage storage;
    private final PlayerTasks tasks;
    private final Predicate<Player> onDuty;
    /** 접속 중인 대기 시민 (메인 스레드에서만). */
    private final Map<UUID, Arrival> waiting = new HashMap<>();
    /** 끝 상태 기록이 진행 중인 시민 (메인 스레드에서만). 같은 시민을 두 번 처리하지 않는다. */
    private final Set<UUID> finishing = new HashSet<>();
    /** 끝 상태 기록에 실패한 시민의 다음 자동 판정 시각 (메인 스레드에서만). DB 장애 때 매초 다시 쓰고 경고를 쌓지 않는다. */
    private final Map<UUID, Long> retryAt = new HashMap<>();
    /** 이번 기동에서 심화를 전달한 시민 (메인 스레드에서만). 전달 대기 삭제와 접속 확인이 엇갈려도 두 번 전달하지 않는다. */
    private final Set<UUID> delivered = new HashSet<>();
    /** 알파 플레이 데이터: 전입 단계 진입 기록 (alpha-data.md ADATA-REQ-005). 연결하지 않으면 기록하지 않는다. */
    private PlayEvents events = PlayEvents.NONE;
    /** 근무 중인 시청 공무원을 언제부터 봤는지 (메인 스레드에서만). 직원별 안내 지연 판정. */
    private final DutyWatch watch = new DutyWatch();
    private static final long RETRY_MILLIS = 30_000L;

    public CityHallArrivals(JavaPlugin plugin, Messages messages, Settings settings, ArrivalStorage storage,
                            PlayerTasks tasks, Predicate<Player> onDuty) {
        this.plugin = plugin;
        this.messages = messages;
        this.settings = settings;
        this.storage = storage;
        this.tasks = tasks;
        this.onDuty = onDuty;
    }

    /** 다음 판정부터 새 대기시간·위치·명령을 쓴다. 확인 간격({@code checkTicks})은 켤 때 값이다. 메인 스레드. */
    public void reload(Settings next) {
        settings = next;
    }

    public void playEvents(PlayEvents events) {
        this.events = java.util.Objects.requireNonNull(events);
    }

    public void enable() {
        if (!settings.enabled()) {
            return;
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::check, settings.checkTicks(), settings.checkTicks());
        plugin.getServer().getOnlinePlayers().forEach(this::load); // /reload 등으로 이미 접속해 있는 시민
    }

    /** [메인] 근무 중인 시청 공무원 수. 부를 때마다 근무 관찰({@link #watch})도 갱신한다. */
    int staffOnDuty(long now) {
        var staff = new java.util.HashMap<UUID, String>();
        for (var player : plugin.getServer().getOnlinePlayers()) {
            if (onDuty.test(player)) {
                staff.put(player.getUniqueId(), player.getName());
            }
        }
        watch.observe(staff, now);
        return staff.size();
    }

    @EventHandler
    public void onTutorialCompleted(TutorialCompletedEvent event) {
        var id = event.player();
        long now = System.currentTimeMillis();
        var arrival = Arrival.start(id, staffOnDuty(now), now);
        // 같은 플레이어에게 여러 번 올 수 있다: 처음 한 번만 기록되고, 이미 있으면 아무것도 하지 않는다
        tasks.run(id, c -> JdbcTransaction.run(c, x -> {
            boolean inserted = storage.insert(x, arrival, now);
            if (inserted && arrival.stage() == Arrival.Stage.ADVANCED) {
                storage.recordAdvance(x, id, Arrival.AdvanceReason.NO_STAFF_AT_START, List.of(), now);
            }
            return inserted;
        }), inserted -> {
            if (!inserted) {
                return;
            }
            if (arrival.stage() == Arrival.Stage.WAITING) {
                startWaiting(arrival);
            } else {
                deliverAdvanced(id);
            }
        }, () -> plugin.getLogger().warning("[시청 전입] 대기 기록 실패: " + id));
    }

    private void startWaiting(Arrival arrival) {
        var player = plugin.getServer().getPlayer(arrival.player());
        if (player == null) {
            return; // 다음 접속 때 load가 이어 받는다
        }
        waiting.put(arrival.player(), arrival);
        events.record(player, "arrival", "waiting");
        if (settings.waitingLocation() != null) {
            player.teleport(settings.waitingLocation());
        }
        messages.send(player, "cityhall.arrival-waiting", "minutes", minutes(waitMillis()), "time", time(waitMillis()));
        var alert = messages.get("cityhall.arrival-staff-alert", "player", player.getName());
        for (var staff : plugin.getServer().getOnlinePlayers()) {
            if (onDuty.test(staff)) {
                staff.sendMessage(alert);
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer());
    }

    private record Loaded(java.util.Optional<Arrival> arrival, boolean pendingAdvanced) {}

    private void load(Player player) {
        var id = player.getUniqueId();
        tasks.run(id, c -> new Loaded(storage.find(c, id), storage.pendingAdvanced(c, id)), loaded -> {
            if (loaded.pendingAdvanced()) {
                deliverAdvanced(id); // 지난번에 전달하지 못한 심화
                return;
            }
            loaded.arrival().filter(a -> a.stage() == Arrival.Stage.WAITING).ifPresent(arrival -> {
                var online = plugin.getServer().getPlayer(id);
                if (online == null || finishing.contains(id)) {
                    return;
                }
                waiting.put(id, arrival);
                long left = arrival.remainingMillis(System.currentTimeMillis(), waitMillis());
                if (left > 0) {
                    messages.send(online, "cityhall.arrival-resume", "minutes", minutes(left), "time", time(left));
                } // 이미 지났으면 다음 판정에서 바로 심화 (AC-004)
            });
        }, () -> plugin.getLogger().warning("[시청 전입] 상태 읽기 실패: " + id));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        waiting.remove(event.getPlayer().getUniqueId()); // 시작 시각은 DB에 있다. 접속하지 않은 시간도 센다
        retryAt.remove(event.getPlayer().getUniqueId());
    }

    /** [메인] 대기 시민마다 심화 조건(5분 경과·근무 공무원 0명)을 본다. */
    void check() {
        long now = System.currentTimeMillis();
        int staff = staffOnDuty(now); // 대기 시민이 없어도 근무 관찰은 이어 간다
        if (waiting.isEmpty()) {
            return;
        }
        for (var arrival : List.copyOf(waiting.values())) {
            if (!finishing.contains(arrival.player()) && retryAt.getOrDefault(arrival.player(), 0L) <= now
                    && arrival.shouldAdvance(staff, now, waitMillis())) {
                var reason = arrival.advanceReason(now, waitMillis());
                var delayed = reason == Arrival.AdvanceReason.TIMEOUT
                        ? watch.continuousSince(arrival.startedAt()) : List.<DutyWatch.Staff>of();
                finish(arrival.player(), Arrival.Stage.ADVANCED, null, now, new Advance(reason, delayed));
            }
        }
    }

    /** 심화 기록에 함께 남길 이유와 지연 직원. */
    private record Advance(Arrival.AdvanceReason reason, List<DutyWatch.Staff> delayed) {}

    /** [메인] {@code /공무 안내 <이름>}: 근무 중인 시청 공무원이 대기 시민의 전입을 마친다. */
    public void guide(Player staff, String[] args) {
        if (!onDuty.test(staff)) {
            messages.send(staff, "cityhall.staff-only");
            return;
        }
        if (args.length < 2) {
            messages.send(staff, "cityhall.arrival-guide-usage");
            return;
        }
        var target = plugin.getServer().getPlayerExact(args[1]);
        if (target == null || !waiting.containsKey(target.getUniqueId()) || finishing.contains(target.getUniqueId())) {
            messages.send(staff, "cityhall.arrival-not-waiting", "player", args[1]);
            return;
        }
        finish(target.getUniqueId(), Arrival.Stage.GUIDED, staff.getUniqueId(), System.currentTimeMillis(), null);
    }

    /** 안내 탭 완성: 접속 중인 대기 시민 이름. */
    public List<String> waitingNames(String prefix) {
        return waiting.keySet().stream().map(plugin.getServer()::getPlayer).filter(p -> p != null)
                .map(Player::getName).filter(n -> n.startsWith(prefix)).sorted().toList();
    }

    /** @param advance 심화일 때 주간 기록에 남길 것 (안내 완료는 null) */
    private void finish(UUID id, Arrival.Stage to, UUID staff, long now, Advance advance) {
        finishing.add(id);
        tasks.run(id, c -> JdbcTransaction.run(c, x -> {
            boolean changed = storage.finish(x, id, to, staff, now);
            if (changed && advance != null) {
                storage.recordAdvance(x, id, advance.reason(), advance.delayed(), now);
            }
            return changed;
        }), changed -> {
            finishing.remove(id);
            waiting.remove(id);
            retryAt.remove(id);
            if (!changed) {
                return; // 다른 쪽(안내·심화)이 먼저 끝냈다
            }
            if (to == Arrival.Stage.GUIDED) {
                deliverGuided(id, staff);
            } else {
                deliverAdvanced(id);
            }
        }, () -> {
            finishing.remove(id); // 대기에 남겨 30초 뒤 판정이나 다음 안내에서 다시 시도. 경고는 연속 실패의 처음 한 번만
            if (retryAt.put(id, System.currentTimeMillis() + RETRY_MILLIS) == null) {
                plugin.getLogger().warning("[시청 전입] " + to + " 기록 실패(30초마다 다시 시도): " + id);
            }
        });
    }

    private void deliverGuided(UUID id, UUID staffId) {
        var player = plugin.getServer().getPlayer(id);
        var staff = staffId == null ? null : plugin.getServer().getPlayer(staffId);
        String staffName = staff != null ? staff.getName()
                : staffId == null ? null : plugin.getServer().getOfflinePlayer(staffId).getName(); // 안내 직후 나간 공무원
        if (staffName == null) {
            staffName = "";
        }
        String playerName = player == null ? plugin.getServer().getOfflinePlayer(id).getName() : player.getName();
        if (player != null) {
            messages.send(player, "cityhall.arrival-guided", "player", staffName);
            events.record(player, "arrival", "guided");
        }
        if (staff != null) {
            messages.send(staff, "cityhall.arrival-guide-done", "player", playerName == null ? "" : playerName);
        }
        run(settings.guidedCommands(), playerName, staffName);
    }

    /** [메인] 심화 전달. 접속해 있지 않으면 전달 대기를 남겨 두고 다음 접속 때 한다. */
    private void deliverAdvanced(UUID id) {
        var player = plugin.getServer().getPlayer(id);
        if (player == null || !delivered.add(id)) {
            return;
        }
        tasks.run(id, c -> JdbcTransaction.run(c, x -> storage.clearPending(x, id)), cleared -> {},
                () -> plugin.getLogger().warning("[시청 전입] 심화 전달 대기를 지우지 못했습니다(다음 기동 뒤 접속 때 다시 전달될 수 있음): " + id));
        if (settings.advancedLocation() != null) {
            player.teleport(settings.advancedLocation());
        }
        messages.send(player, "cityhall.arrival-advanced");
        events.record(player, "arrival", "advanced");
        if (settings.advancedCommandDelayTicks() == 0) {
            run(settings.advancedCommands(), player.getName(), "");
            return;
        }
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var online = plugin.getServer().getPlayer(id);
            if (online != null) {
                run(settings.advancedCommands(), online.getName(), "");
            }
        }, settings.advancedCommandDelayTicks());
    }

    private void run(List<String> commands, String player, String staff) {
        if (player == null) {
            return;
        }
        var server = plugin.getServer();
        for (var command : commands) {
            server.dispatchCommand(server.getConsoleSender(), command.replace("{player}", player).replace("{staff}", staff));
        }
    }

    /** 대기시간 (cityhall.arrival.wait-seconds에 time.yml scale.cityhall-arrival을 곱한 값). 판정할 때마다 읽어 reload가 다음 판정부터 적용된다. */
    private long waitMillis() {
        return TimeSettings.millis("cityhall-arrival", settings.waitMillis());
    }

    /** 안내 문구의 시간 ("30초", "5분"). */
    private static String time(long millis) {
        return DurationText.ofSeconds((millis + 999) / 1000);
    }

    private static long minutes(long millis) {
        return Math.max(1, (millis + 59_999) / 60_000);
    }
}
