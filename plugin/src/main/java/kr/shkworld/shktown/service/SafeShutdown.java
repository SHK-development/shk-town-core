package kr.shkworld.shktown.service;

import kr.shkworld.shktown.core.common.ServiceGate;

import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 안전 종료 (operations.md). 신규 요청을 막고({@link ServiceGate}), 진행 중인 플레이어 DB 작업과 경제 거래가 끝나기를
 * <b>매 틱 확인</b>한 뒤(메인 스레드를 막지 않음) 접속자를 저장·퇴장시키고 {@code Server.shutdown()}을 부른다.
 *
 * <p>마감을 넘기면 남은 작업을 SEVERE로 남기고 종료를 그대로 진행한다 (S9 D1). 남은 거래의 단계 기록은
 * {@code onDisable}이 한다. 일반 {@code /stop}은 가로채지 않는다 (비상 종료 수단 유지).
 *
 * <p>향후 정기 재시작 스케줄러는 {@link #begin}을 부른다 (S9 범위 밖).
 */
public final class SafeShutdown implements Listener {
    /** 종료 대기 대상. 메인 스레드에서 호출된다. */
    public interface Workload {
        /** 결과 콜백이 아직 실행되지 않은 플레이어 DB 작업 수. */
        int pendingTasks();

        /** 외부 작업(출금 등)이 진행 중일 수 있는 거래 설명 (ID와 단계). */
        List<String> unfinished();
    }

    private static final long PROGRESS_LOG_TICKS = 100;
    private static final String KICK_MESSAGE = "서버가 종료됩니다. 잠시 후 다시 접속해 주세요.";

    private final JavaPlugin plugin;
    private final ServiceGate gate;
    private final Clock clock;
    private Duration timeout;
    private final Workload workload;
    private BukkitTask task;
    private long ticks;

    public SafeShutdown(JavaPlugin plugin, ServiceGate gate, Clock clock, Duration timeout, Workload workload) {
        this.plugin = plugin;
        this.gate = gate;
        this.clock = clock;
        this.timeout = timeout;
        this.workload = workload;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** [메인] 최대 대기 시간을 바꾼다. 이미 시작한 종료 준비의 마감 시각은 그대로다. */
    public void timeout(Duration timeout) {
        this.timeout = timeout;
    }

    public Duration timeout() {
        return timeout;
    }

    /** [메인] 종료 준비를 시작한다. 이미 준비 중이거나 종료 중이면 false. */
    public boolean begin(String reason) {
        if (!gate.beginDrain(reason, clock.instant(), timeout)) {
            return false;
        }
        plugin.getLogger().warning("안전 종료 준비 시작: 사유=" + reason + ", 최대 대기 " + timeout.toSeconds()
                + "초. 신규 접속·명령·채집·상점 거래를 막고 진행 중인 작업을 기다립니다.");
        plugin.getServer().broadcast(Component.text("[SHK] 서버 종료를 준비합니다 (" + reason
                + "). 새 작업은 받지 않으며 진행 중인 작업이 끝나면 종료됩니다."));
        ticks = 0;
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        return true;
    }

    /** 점검 직전 차단(/shkmaint) 중인가. 이때는 종료 준비를 시작·취소하지 않는다. */
    public boolean maintenanceDraining() {
        return gate.drainingBy(ServiceGate.Owner.MAINTENANCE);
    }

    /** [메인] 종료 준비를 취소한다. STOPPING 이후와 점검 직전 차단은 취소하지 않는다. */
    public boolean cancel() {
        if (!gate.cancel(ServiceGate.Owner.SHUTDOWN)) {
            return false;
        }
        stopTask();
        plugin.getLogger().warning("안전 종료 준비를 취소했습니다. 신규 요청을 다시 받습니다.");
        plugin.getServer().broadcast(Component.text("[SHK] 서버 종료 준비가 취소되었습니다."));
        return true;
    }

    /** [메인] 상태 설명. */
    public String status() {
        var drain = gate.drain();
        var builder = new StringBuilder("상태=").append(gate.state());
        drain.ifPresent(d -> builder.append(", 사유=").append(d.reason())
                .append(", 남은 시간=").append(Math.max(0, Duration.between(clock.instant(), d.deadline()).toSeconds()))
                .append("초"));
        builder.append(", 대기 중 DB 작업=").append(workload.pendingTasks())
                .append(", 진행 중 거래=").append(workload.unfinished());
        return builder.toString();
    }

    void tick() {
        if (!gate.drainingBy(ServiceGate.Owner.SHUTDOWN)) {
            stopTask();
            return;
        }
        ticks++;
        int pending = workload.pendingTasks();
        var unfinished = workload.unfinished();
        if (pending == 0 && unfinished.isEmpty()) {
            plugin.getLogger().info("진행 중인 작업이 모두 끝났습니다. 서버를 종료합니다.");
            finish();
            return;
        }
        Instant now = clock.instant();
        if (gate.expired(now)) {
            // S9 D1: 기다리지 않고 종료를 계속한다. 남은 거래의 단계는 onDisable이 기록한다.
            plugin.getLogger().severe("안전 종료 대기 시간 초과: 대기 중 DB 작업=" + pending + ", 진행 중 거래=" + unfinished
                    + ". 종료를 계속합니다 (남은 거래는 종료 기록 후 재시작 시 보류로 반영).");
            finish();
            return;
        }
        if (ticks % PROGRESS_LOG_TICKS == 0) {
            plugin.getLogger().info("안전 종료 대기 중: 대기 중 DB 작업=" + pending + ", 진행 중 거래=" + unfinished);
        }
    }

    private void finish() {
        if (!gate.beginStopping()) {
            return;
        }
        stopTask();
        var server = plugin.getServer();
        for (var player : List.copyOf(server.getOnlinePlayers())) {
            try {
                player.saveData();
            } catch (RuntimeException e) {
                plugin.getLogger().warning("종료 전 플레이어 저장 실패: " + player.getUniqueId() + " " + e);
            }
            player.kick(Component.text(KICK_MESSAGE));
        }
        server.shutdown();
    }

    private void stopTask() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (!gate.accepting()) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, Component.text(gate.refusal()));
        }
    }
}
