package kr.shkworld.shktown.service.civil;

import io.papermc.paper.event.player.AsyncChatEvent;
import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.bank.LedgerKind;
import kr.shkworld.shktown.core.civil.ActiveHeadcount;
import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.civil.CivilRules.Agency;
import kr.shkworld.shktown.core.civil.CivilRules.Duty;
import kr.shkworld.shktown.core.civil.CivilRules.Rank;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.treasury.DeficitAlerts;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.persistence.civil.CivilStorage.Member;
import kr.shkworld.shktown.persistence.civil.CivilStorage.WorkDay;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.service.bank.LedgerHook;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 공무직 근무 (docs/specs/public/civil-service.md, T-CORE-028 1단계): 출퇴근, AFK·접속 종료, 근무시간 누적, 60분마다 급여.
 *
 * <ul>
 *   <li>출근 상태는 메모리에만 있다. 서버를 재시작하면 모두 퇴근이고, 근무 초·지급 시간은 DB에 날짜별로 남는다.</li>
 *   <li>근무 초는 1초마다 메모리에 세고 60초마다(그리고 퇴근·접속 종료·날짜 변경·종료 때) DB에 더한다.</li>
 *   <li>급여 1회 보장: 지급 시간 표시({@code markPaid}, 직전 값 조건)와 공금 출금(참조 {@code civil:<UUID>:<날짜>:<시간>},
 *       장부 참조 UNIQUE)과 세금 입금을 한 트랜잭션으로 커밋한 뒤 지갑에 넣는다. 지갑 입금이 실패하면 공금·세금을 되돌리고
 *       SEVERE로 남긴다(그 시간은 지급 표시가 남아 수동 지급 대상). 알바 급여와 같은 순서다.</li>
 * </ul>
 * 메인 스레드 전용(채팅 활동 기록만 비동기 스레드에서 {@link #activity}에 쓴다).
 */
public final class CivilService implements Listener {
    public static final String NODE = "shktown.civil.";
    private static final UUID SYSTEM = new UUID(0, 0);
    private static final int FLUSH_SECONDS = 60;
    /** time.yml scale의 키: 유급 근무 1시간의 길이. */
    private static final String TIME_ACTIVITY = "civil-duty";

    private final JavaPlugin plugin;
    private volatile CivilRules rules;
    private final CivilStorage storage;
    private final TreasuryStorage treasury;
    private final DeficitAlerts alerts;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;

    private final Map<UUID, Session> sessions = new HashMap<>();
    /** 접속 종료 유예 중인 출근자 → 유예가 끝나는 시각(ms). */
    private final Map<UUID, Graced> graced = new HashMap<>();
    /** 마지막 활동 시각(ms). 채팅은 비동기 스레드에서 쓴다. */
    private final Map<UUID, Long> activity = new ConcurrentHashMap<>();
    /** 기관별 동시 출근 한도 (DB 값, 없으면 하한). */
    private final Map<String, Integer> caps = new HashMap<>();
    /** 근무가 끝날 때(퇴근·강제 퇴근·AFK 자동 퇴근) 알릴 곳. 무전 끄기 등. */
    private final java.util.List<java.util.function.Consumer<UUID>> dutyEndListeners = new java.util.ArrayList<>();
    /** 출근했을 때 알릴 곳. 근무용 물품 지급 등. */
    private final java.util.List<java.util.function.Consumer<Player>> dutyStartListeners = new java.util.ArrayList<>();
    /** 직접 출퇴근할 수 있는 자리인지. 자동·강제 퇴근은 보지 않는다. */
    private java.util.function.BiPredicate<Player, Session> clockPlace = (player, session) -> true;
    /** 인벤토리 밖(장비창, 외형 칸, 장비 우편)에 있는 물품을 없애고 개수를 돌려준다. */
    private java.util.function.ToIntBiFunction<Player, java.util.Collection<String>> wornRemover = (player, items) -> 0;
    private final java.util.List<java.util.function.Consumer<Player>> dutyResumeListeners = new java.util.ArrayList<>();
    /** 흉조 상태인지 (POL-108). 절도가 꺼져 있으면 아무도 아니다. */
    private java.util.function.Predicate<UUID> omen = id -> false;
    /** 서버가 마지막으로 본 근무일 (자정 소멸 기록 시점). */
    private LocalDate serverDay;
    /** 자정 뒤 앞 날짜 저장이 끝나기를 기다렸다가 소멸분을 기록한다(초). */
    private static final long EXPIRE_LOG_DELAY_TICKS = 20L * 90;

    private record Graced(Session session, long until) {}

    /** 접속 중인 소속자. */
    public final class Session {
        final UUID id;
        Member member;
        Agency agency;
        Rank rank;
        boolean onDuty;
        boolean afk;
        LocalDate day;
        WorkDay record = WorkDay.EMPTY;
        long pending;
        boolean paying;
        /** 처리 중인 급여 참조 (종료 기록용). */
        String payingRef;
        PermissionAttachment attachment;

        Session(UUID id, Member member, Agency agency, Rank rank, LocalDate day) {
            this.id = id;
            this.member = member;
            this.agency = agency;
            this.rank = rank;
            this.day = day;
        }

        public UUID id() {
            return id;
        }

        public String name() {
            return member.name();
        }

        public Agency agency() {
            return agency;
        }

        public Rank rank() {
            return rank;
        }

        public Optional<Duty> duty() {
            return agency.duty();
        }

        public boolean head() {
            return rank.head();
        }

        /** 근무 기관이고 출근 중이거나 기관장이다. */
        public boolean working() {
            return agency.duty().isPresent() && (onDuty || head());
        }

        public boolean onDuty() {
            return onDuty;
        }

        public boolean afk() {
            return afk;
        }

        /** 오늘 누적 근무 초 (DB + 아직 쓰지 않은 초). */
        public long workedSeconds() {
            return record.workedSeconds() + pending;
        }

        public int paidHours() {
            return record.paidHours();
        }

        public boolean overtimeAllowed() {
            return agency.duty().map(d -> !d.needsApproval(rank)).orElse(head()) || record.overtimeApproved();
        }
    }

    public CivilService(JavaPlugin plugin, CivilRules rules, CivilStorage storage, TreasuryStorage treasury,
                        DeficitAlerts alerts, PlayerTasks tasks, ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.rules = rules;
        this.storage = storage;
        this.treasury = treasury;
        this.alerts = alerts;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
    }

    public CivilRules rules() {
        return rules;
    }

    /**
     * 다시 읽은 규칙으로 바꾼다. 출근 상태와 오늘 근무 기록은 그대로 두고, 접속 중인 근무자와 접속 종료 유예 중인 근무자가 새 기관·직급 값을
     * 보게 한다. 이미 지급한 시간은 다시 계산하지 않는다. 메인 스레드.
     *
     * @throws IllegalArgumentException 켠 채로 바꿀 수 없는 변경일 때 ({@link CivilRules#cannotSwitchTo})
     */
    public void reload(CivilRules next) {
        checkReload(next);
        rules = next;
        sessions.values().forEach(session -> rebind(session, next));
        graced.values().forEach(held -> rebind(held.session(), next));
        prepareAgencies();
    }

    public void checkReload(CivilRules next) {
        var reasons = rules.cannotSwitchTo(next);
        if (!reasons.isEmpty()) {
            throw new IllegalArgumentException("서버를 켠 채로 바꿀 수 없는 항목입니다(되돌리거나 재시작): " + String.join(", ", reasons));
        }
    }

    private static void rebind(Session session, CivilRules next) {
        session.agency = next.agency(session.agency.id()).orElseThrow();
        session.rank = session.agency.rank(session.rank.code()).orElseThrow();
    }

    /**
     * 유급 근무 1시간으로 치는 근무 초 (time.yml scale.civil-duty, 알파 가속 POL-110). 쓸 때마다 읽으므로 {@code /shktime reload}가
     * 바로 반영된다. 근무 초(DB)는 실제 초 그대로 두고 지급 시간 수만 이 길이로 다시 계산하므로, 지급 기록(시간 번호)은 그대로 이어진다.
     */
    public long hourSeconds() {
        return TimeSettings.seconds(TIME_ACTIVITY, Duty.HOUR_SECONDS);
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        prepareAgencies();
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
        for (var player : plugin.getServer().getOnlinePlayers()) {
            activity.put(player.getUniqueId(), System.currentTimeMillis());
            load(player);
        }
    }

    /** 기관 공금 계정을 준비하고 동시 출근 한도를 읽는다. */
    private void prepareAgencies() {
        var duties = rules.agencies().values().stream().filter(a -> a.duty().isPresent()).toList();
        tasks.run(SYSTEM, connection -> JdbcTransaction.run(connection, c -> {
            var loaded = new HashMap<String, Integer>();
            long now = System.currentTimeMillis();
            for (var agency : duties) {
                var duty = agency.duty().orElseThrow();
                treasury.ensureAccount(c, duty.fundAccount(), duty.fundName(), now);
                loaded.put(agency.id(), storage.cap(c, agency.id()).orElse(duty.minCap()));
            }
            return loaded;
        }), loaded -> caps.putAll(loaded), () -> plugin.getLogger().severe("[공무직] 기관 공금 계정·동시 출근 한도를 읽지 못했습니다."));
    }

    /** 플러그인 종료: 아직 쓰지 않은 근무 초를 동기로 저장한다 (출근 상태는 사라진다). */
    public void close(DataSource database) {
        var all = new java.util.ArrayList<>(sessions.values());
        graced.values().forEach(g -> all.add(g.session()));
        for (var session : all) {
            if (session.payingRef != null) {
                // 공금 출금 커밋 뒤 지갑 입금 콜백이 버려졌을 수 있다: 장부에 ref가 있고 "급여:" 로그가 없으면 수동 지급
                plugin.getLogger().severe("[공무직] 종료 중 급여 처리가 끝나지 않았습니다(확인 필요): " + session.payingRef
                        + " — 국고 장부에 이 ref 출금이 있고 '급여:' 완료 로그가 없으면 지갑에 수동 지급");
            }
            if (session.pending <= 0) {
                continue;
            }
            try {
                long seconds = session.pending;
                session.pending = 0;
                JdbcTransaction.run(database, c -> storage.addSeconds(c, session.id, session.day, session.agency.id(),
                        seconds, System.currentTimeMillis()));
            } catch (SQLException e) {
                plugin.getLogger().log(Level.WARNING, "[공무직] 종료 중 근무 시간을 저장하지 못했습니다: " + session.id, e);
            }
        }
        sessions.clear();
        graced.clear();
    }

    // ---- 조회 (다른 기능 연동) ----

    public Optional<Session> session(UUID id) {
        return Optional.ofNullable(sessions.get(id));
    }

    /** 추가근무 승인 대기 한 사람. */
    public record Waiting(UUID id, String name, long pendingSeconds) {}

    private record Queue(LocalDate day, List<CivilStorage.Unapproved> rows, long readAt) {}

    /** 기관별 승인 대기 DB 읽기 결과 (메인 스레드에서만 쓴다). */
    private final Map<String, Queue> queues = new HashMap<>();
    private final java.util.Set<String> queueLoading = new java.util.HashSet<>();
    private static final long QUEUE_TTL_MS = 5_000;

    /**
     * 오늘 추가근무 승인 대기 (POL-090: 퇴근·접속 종료 뒤에도 남고 날짜가 바뀌면 사라진다). 퇴근했거나 접속하지 않은 직원은
     * DB 기록(최대 몇 초 전)으로, 접속 중인 직원은 세션의 최신 값으로 센다. 대기 분이 많은 순. 메인 스레드.
     */
    public List<Waiting> overtimeWaiting(String agencyId) {
        var agency = rules.agency(agencyId).orElse(null);
        var duty = agency == null ? null : agency.duty().orElse(null);
        if (duty == null || !duty.overtimeApproval()) {
            return List.of();
        }
        var today = rules.day(Instant.now());
        long hourSeconds = hourSeconds();
        refreshQueue(agencyId, duty, today, hourSeconds);
        var waiting = new java.util.LinkedHashMap<UUID, Waiting>();
        var queue = queues.get(agencyId);
        if (queue != null && queue.day().equals(today)) {
            for (var row : queue.rows()) {
                var member = row.member();
                var rank = agency.rank(member.rank()).orElse(null);
                if (rank == null || !duty.needsApproval(rank) || sessions.containsKey(member.id())) {
                    continue;
                }
                long pending = duty.pendingOvertimeSeconds(row.record().workedSeconds(), row.record().overtimeApproved(), hourSeconds);
                if (pending > 0) {
                    waiting.put(member.id(), new Waiting(member.id(), member.name(), pending));
                }
            }
        }
        for (var session : sessions.values()) {
            if (!session.agency.id().equals(agencyId) || session.head() || !session.day.equals(today)) {
                continue;
            }
            long pending = duty.pendingOvertimeSeconds(session.workedSeconds(), session.overtimeAllowed(), hourSeconds);
            if (pending > 0) {
                waiting.put(session.id, new Waiting(session.id, session.name(), pending));
            }
        }
        return waiting.values().stream()
                .sorted(java.util.Comparator.comparingLong(Waiting::pendingSeconds).reversed()
                        .thenComparing(Waiting::name))
                .toList();
    }

    private void refreshQueue(String agencyId, Duty duty, LocalDate today, long hourSeconds) {
        var queue = queues.get(agencyId);
        if (queueLoading.contains(agencyId) || queue != null && queue.day().equals(today)
                && System.currentTimeMillis() - queue.readAt() < QUEUE_TTL_MS) {
            return;
        }
        queueLoading.add(agencyId);
        tasks.run(SYSTEM, c -> storage.unapproved(c, agencyId, today, duty.basicSeconds(hourSeconds)), rows -> {
            queueLoading.remove(agencyId);
            queues.put(agencyId, new Queue(today, rows, System.currentTimeMillis()));
        }, () -> queueLoading.remove(agencyId));
    }

    /** 그 기관에서 근무 중(출근 또는 기관장)인가. 시청 도움 요청 등. */
    public boolean working(Player player, String agency) {
        var session = sessions.get(player.getUniqueId());
        return session != null && session.agency.id().equals(agency) && session.working();
    }

    /**
     * 활동 중인 근무자 수 ({@link ActiveHeadcount}): 접속 중이고 AFK가 아닌 근무자(기관장 포함)와 접속 종료 유예 중인 출근자.
     * 기절 시간 판정의 "활동 구급대원"(의료대원 기획서), 경찰 시스템 범죄 인원(CIVIL-REQ-029, POL-097)에 쓴다.
     */
    public int active(String agency) {
        int count = 0;
        for (var session : sessions.values()) {
            if (session.agency.id().equals(agency) && ActiveHeadcount.counts(session.working(), session.afk, false)) {
                count++;
            }
        }
        for (var g : graced.values()) {
            if (g.session().agency.id().equals(agency) && ActiveHeadcount.counts(true, g.session().afk, true)) {
                count++;
            }
        }
        return count;
    }

    /** 그 기관에서 지금 근무 중(출근 또는 기관장)인 접속자 ID. AFK도 근무 중이다. 경찰 신고 알림 등. 메인 스레드 전용. */
    public java.util.Set<UUID> workingIds(String agency) {
        var ids = new java.util.LinkedHashSet<UUID>();
        for (var session : sessions.values()) {
            if (session.agency.id().equals(agency) && session.working()) {
                ids.add(session.id);
            }
        }
        return ids;
    }

    /** 출근 중인 일반 직원 수 (기관장 제외, 유예 포함) — 동시 출근 한도 판정. */
    public int staffOnDuty(String agency) {
        int count = 0;
        for (var session : sessions.values()) {
            if (session.agency.id().equals(agency) && session.onDuty) {
                count++;
            }
        }
        for (var g : graced.values()) {
            if (g.session().agency.id().equals(agency)) {
                count++;
            }
        }
        return count;
    }

    public int cap(String agency) {
        return caps.getOrDefault(agency, rules.agency(agency).flatMap(Agency::duty).map(Duty::minCap).orElse(0));
    }

    /** 명령에서 한도를 바꾼 뒤 메모리 값을 맞춘다. */
    public void capChanged(String agency, int cap) {
        caps.put(agency, cap);
    }

    // ---- 접속 ----

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        activity.put(player.getUniqueId(), System.currentTimeMillis());
        load(player);
    }

    /** 소속·오늘 기록을 읽어 세션을 만든다. 소속이 바뀐 뒤(명령)에도 부른다. */
    public void load(Player player) {
        var id = player.getUniqueId();
        var day = rules.day(Instant.now());
        tasks.run(id, c -> {
            var member = storage.member(c, id);
            return member.isEmpty() ? null : new Loaded(member.get(), storage.day(c, id, day));
        }, loaded -> apply(id, day, loaded), () -> plugin.getLogger().warning("[공무직] 소속을 읽지 못했습니다: " + id));
    }

    private record Loaded(Member member, WorkDay record) {}

    private void apply(UUID id, LocalDate day, Loaded loaded) {
        var player = plugin.getServer().getPlayer(id);
        if (player == null) {
            return;
        }
        var previous = sessions.remove(id);
        var held = graced.remove(id);
        if (previous == null && held != null) {
            previous = held.session();
        }
        var agency = loaded == null ? null : rules.agency(loaded.member().agency()).orElse(null);
        var rank = agency == null ? null : agency.rank(loaded.member().rank()).orElse(null);
        if (loaded != null && rank == null) {
            plugin.getLogger().warning("[공무직] 설정에 없는 기관·직급이라 적용하지 않습니다: " + id + " " + loaded.member());
        }
        removeFormerAgencyItems(player, rank == null ? null : agency.id());
        if (rank == null) {
            if (previous != null) {
                if (previous.onDuty) {
                    endDuty(previous, player, "civil.clocked-out-removed");
                } else {
                    flush(previous);
                }
                clearPermissions(previous);
            }
            return;
        }
        var session = new Session(id, loaded.member(), agency, rank, day);
        session.record = loaded.record();
        boolean keep = previous != null && previous.onDuty && previous.agency.id().equals(agency.id()) && !rank.head();
        if (previous != null) {
            flush(previous); // 새 세션의 기록은 다음 저장 결과(그날 합계)로 맞춰진다
            clearPermissions(previous);
            if (previous.onDuty && !keep) {
                removeItems(player, previous.agency, rank.head() && previous.agency.id().equals(agency.id()));
            }
        }
        session.onDuty = keep;
        sessions.put(id, session);
        applyPermissions(session, player);
        payDue(session); // 지난번 지급이 실패해 남은 시간이 있으면 이어서
        if (previous != null && previous.onDuty && !keep) { // 근무 중에 기관이 바뀌거나 기관장이 됐다
            for (var listener : dutyEndListeners) {
                listener.accept(id);
            }
        }
        if (held != null && keep) {
            messages.tell(player, "civil.rejoined");
            for (var listener : dutyResumeListeners) {
                listener.accept(player);
            }
        }
        if (!session.onDuty) {
            removeItems(player, agency, rank.head()); // 접속 종료 중 퇴근했으면 다음 접속에 회수 (경찰 기획서)
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        activity.remove(id);
        var session = sessions.remove(id);
        if (session == null) {
            return;
        }
        clearPermissions(session); // 접속 중일 때 떼어 낸다 (다시 접속하면 새로 붙인다)
        flush(session);
        if (!session.onDuty) {
            return;
        }
        var duty = session.agency.duty().orElseThrow();
        if (duty.disconnectGrace().isZero()) {
            session.onDuty = false;
            removeItems(player, session.agency, session.head());
            plugin.getLogger().info("[공무직] 접속 종료 즉시 퇴근: " + player.getName() + " " + session.agency.id());
        } else {
            graced.put(id, new Graced(session, System.currentTimeMillis() + duty.disconnectGrace().toMillis()));
        }
    }

    /** 흉조 상태이면 근무 시간이 멈춘다 (POL-108). 메인 스레드에서 불린다. */
    public void omen(java.util.function.Predicate<UUID> omen) {
        this.omen = java.util.Objects.requireNonNull(omen);
    }

    // ---- 활동 (AFK) ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.hasChangedPosition() || event.hasChangedOrientation()) {
            activity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChat(AsyncChatEvent event) {
        activity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        activity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) {
        activity.put(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    // ---- 1초 주기 ----

    void tick() {
        long now = System.currentTimeMillis();
        var today = rules.day(Instant.ofEpochMilli(now));
        if (serverDay == null) {
            serverDay = today;
        } else if (!serverDay.equals(today)) {
            var ended = serverDay;
            serverDay = today;
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> logExpired(ended), EXPIRE_LOG_DELAY_TICKS);
        }
        var expired = graced.entrySet().stream().filter(e -> e.getValue().until() <= now).map(Map.Entry::getKey).toList();
        for (var id : expired) {
            var g = graced.remove(id);
            g.session().onDuty = false;
            flush(g.session());
            plugin.getLogger().info("[공무직] 접속 종료 유예가 지나 퇴근: " + g.session().member.name() + " "
                    + g.session().agency.id() + " (장비는 다음 접속 때 회수)");
        }
        for (var session : List.copyOf(sessions.values())) {
            var player = plugin.getServer().getPlayer(session.id);
            if (player == null || session.agency.duty().isEmpty()) {
                continue;
            }
            if (!today.equals(session.day)) {
                rollover(session, today);
            }
            boolean afk = now - activity.getOrDefault(session.id, now) >= rules.afkAfter().toMillis();
            if (afk != session.afk) {
                session.afk = afk;
                afkChanged(session, player);
            }
            if (kr.shkworld.shktown.core.civil.WorkClock.accrues(session.working(), session.afk, omen.test(session.id))) {
                session.pending++;
                if (session.pending >= FLUSH_SECONDS) {
                    flush(session);
                }
            }
        }
    }

    /** 00:00: 앞 날짜 초를 쓰고 새 날짜로 센다 (60분 미만 나머지는 지급 없이 끝난다). */
    private void rollover(Session session, LocalDate today) {
        flush(session);
        session.day = today;
        session.record = WorkDay.EMPTY;
        var id = session.id;
        tasks.run(id, c -> storage.day(c, id, today), record -> {
            if (today.equals(session.day)) {
                session.record = new WorkDay(record.workedSeconds(), record.paidHours(), record.overtimeApproved());
            }
        }, () -> plugin.getLogger().warning("[공무직] 새 근무일 기록을 읽지 못했습니다: " + id));
    }

    /**
     * 날짜가 바뀌면 그날 지급되지 않은 시간(60분 미만 나머지, 승인받지 못한 추가근무)은 사라진다 (개발자 답변 2026-12-16).
     * 사라진 추가근무 시간을 기록으로 남긴다. 근무 초는 6시간을 넘어도 그대로 남는다(실적·출근 파악).
     */
    private void logExpired(LocalDate day) {
        tasks.run(SYSTEM, c -> storage.days(c, day), rows -> {
            for (var row : rows) {
                var duty = rules.agency(row.agency()).flatMap(Agency::duty).orElse(null);
                if (duty == null) {
                    continue;
                }
                var record = row.record();
                long hourSeconds = hourSeconds();
                int allowed = duty.payableHours(record.workedSeconds(), true, hourSeconds);
                int lost = allowed - Math.max(record.paidHours(), duty.payableHours(record.workedSeconds(),
                        record.overtimeApproved() || !duty.overtimeApproval(), hourSeconds));
                if (lost > 0) {
                    plugin.getLogger().info("[공무직] 승인 대기 추가근무 소멸: player=" + row.id() + ", " + row.agency() + ", " + day
                            + ", " + lost + "시간 (근무 " + record.workedSeconds() / 60 + "분, 지급 " + record.paidHours() + "시간)");
                }
            }
        }, () -> plugin.getLogger().warning("[공무직] " + day + " 승인 대기 소멸 기록을 읽지 못했습니다."));
    }

    private void afkChanged(Session session, Player player) {
        var duty = session.agency.duty().orElseThrow();
        if (!session.afk) {
            if (session.working()) {
                messages.tell(player, "civil.afk-resumed");
            }
            return;
        }
        if (session.onDuty && duty.afkClocksOut()) {
            endDuty(session, player, "civil.clocked-out-afk");
            plugin.getLogger().info("[공무직] AFK 자동 퇴근: " + player.getName() + " " + session.agency.id());
            return;
        }
        if (!session.working()) {
            return;
        }
        messages.tell(player, "civil.afk-paused");
        if (session.head()) {
            return;
        }
        for (var other : sessions.values()) {
            if (other != session && other.agency == session.agency && duty.afkNotify().contains(other.rank.code())) {
                var target = plugin.getServer().getPlayer(other.id);
                if (target != null) {
                    messages.tell(target, "civil.afk-alert", "player", player.getName(), "rank", session.rank.name());
                }
            }
        }
    }

    // ---- 출퇴근 ----

    public enum ClockIn { OK, NOT_MEMBER, NO_DUTY, HEAD, ALREADY, FULL, CLOSED, WRONG_PLACE }

    public enum ClockOut { OK, NOT_ON_DUTY, WRONG_PLACE }

    public void clockPlace(java.util.function.BiPredicate<Player, Session> place) {
        clockPlace = place;
    }

    public void wornRemover(java.util.function.ToIntBiFunction<Player, java.util.Collection<String>> remover) {
        wornRemover = remover;
    }

    public ClockIn clockIn(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session == null) {
            return ClockIn.NOT_MEMBER;
        }
        if (session.agency.duty().isEmpty()) {
            return ClockIn.NO_DUTY;
        }
        if (session.head()) {
            return ClockIn.HEAD;
        }
        if (session.onDuty) {
            return ClockIn.ALREADY;
        }
        if (!clockPlace.test(player, session)) {
            return ClockIn.WRONG_PLACE;
        }
        if (!gate.accepting()) {
            return ClockIn.CLOSED;
        }
        if (staffOnDuty(session.agency.id()) >= cap(session.agency.id())) {
            return ClockIn.FULL;
        }
        session.onDuty = true;
        session.afk = false;
        activity.put(player.getUniqueId(), System.currentTimeMillis());
        applyPermissions(session, player);
        plugin.getLogger().info("[공무직] 출근: " + player.getName() + " " + session.agency.id() + " " + session.rank.code());
        for (var listener : dutyStartListeners) {
            listener.accept(player);
        }
        return ClockIn.OK;
    }

    /** 본인 퇴근. */
    public ClockOut clockOut(Player player) {
        var session = sessions.get(player.getUniqueId());
        if (session == null || !session.onDuty) {
            return ClockOut.NOT_ON_DUTY;
        }
        if (!clockPlace.test(player, session)) {
            return ClockOut.WRONG_PLACE;
        }
        endDuty(session, player, "civil.clocked-out");
        plugin.getLogger().info("[공무직] 퇴근: " + player.getName() + " " + session.agency.id());
        return ClockOut.OK;
    }

    /** 강제 퇴근 (관리 직급). 유예 중인 대상도 끝낸다. @return 출근 중이었으면 true */
    public boolean forceOut(UUID target, String by) {
        var held = graced.remove(target);
        if (held != null) {
            held.session().onDuty = false;
            flush(held.session());
            plugin.getLogger().info("[공무직] 강제 퇴근(접속 종료 유예 중): " + target + " by " + by);
            return true;
        }
        var session = sessions.get(target);
        var player = plugin.getServer().getPlayer(target);
        if (session == null || player == null || !session.onDuty) {
            return false;
        }
        endDuty(session, player, "civil.clocked-out-forced");
        plugin.getLogger().info("[공무직] 강제 퇴근: " + player.getName() + " by " + by);
        return true;
    }

    /** 퇴근 처리: 시간 저장, 근무 권한 해제, 기관 전용 물품 회수, 알림(메시지 키가 있으면). */
    private void endDuty(Session session, Player player, String messageKey) {
        flush(session);
        session.onDuty = false;
        applyPermissions(session, player);
        removeItems(player, session.agency, session.head());
        if (messageKey != null && player.isOnline()) {
            messages.send(player, messageKey);
        }
        for (var listener : dutyEndListeners) {
            listener.accept(session.id);
        }
    }

    /** 출근했을 때 부를 것을 등록한다 (메인 스레드). */
    public void onDutyStart(java.util.function.Consumer<Player> listener) {
        dutyStartListeners.add(listener);
    }

    /** 출근한 채 나갔다가 유예 안에 돌아와 근무가 이어질 때 부를 것을 등록한다 (메인 스레드). 접속 직후에는 아직 근무 중이 아니다. */
    public void onDutyResume(java.util.function.Consumer<Player> listener) {
        dutyResumeListeners.add(listener);
    }

    /** 근무가 끝날 때 부를 것을 등록한다 (메인 스레드). */
    public void onDutyEnd(java.util.function.Consumer<UUID> listener) {
        dutyEndListeners.add(listener);
    }

    /**
     * 추가근무 승인을 반영하고 밀린 시간을 바로 지급한다 (명령이 DB에 쓴 뒤). 대상이 접속해 있지 않거나 지난 날짜면
     * DB 기록으로 임시 세션을 만들어 지급한다 (지갑 입금은 접속 여부와 관계없다).
     */
    public void overtimeApproved(UUID target, LocalDate day) {
        // 목록에서 바로 빼고, 다음 읽기에서 DB를 다시 본다
        queues.replaceAll((agency, queue) -> new Queue(queue.day(), queue.rows().stream()
                .filter(row -> !row.member().id().equals(target)).toList(), 0));
        var session = sessions.get(target);
        if (session != null && session.day.equals(day)) {
            session.record = new WorkDay(session.record.workedSeconds(), session.record.paidHours(), true);
            payDue(session);
            return;
        }
        tasks.run(target, c -> {
            var member = storage.member(c, target);
            return member.isEmpty() ? null : new Loaded(member.get(), storage.day(c, target, day));
        }, loaded -> {
            var agency = loaded == null ? null : rules.agency(loaded.member().agency()).orElse(null);
            var rank = agency == null ? null : agency.rank(loaded.member().rank()).orElse(null);
            if (rank == null || agency.duty().isEmpty()) {
                return;
            }
            var away = new Session(target, loaded.member(), agency, rank, day);
            away.record = loaded.record();
            payDue(away);
        }, () -> plugin.getLogger().warning("[공무직] 승인된 추가근무를 지급하려고 기록을 읽지 못했습니다: " + target + " " + day));
    }

    // ---- 근무 초 저장·급여 ----

    private void flush(Session session) {
        long seconds = session.pending;
        if (seconds <= 0) {
            return;
        }
        session.pending = 0;
        var day = session.day;
        var id = session.id;
        var agency = session.agency.id();
        tasks.run(id, connection -> JdbcTransaction.run(connection, c -> storage.addSeconds(c, id, day, agency, seconds,
                System.currentTimeMillis())), record -> {
            if (day.equals(session.day)) {
                session.record = record;
                payDue(session);
            } else {
                // 자정 직전에 채운 시간: 앞 날짜 기록으로 지급한다 (그 날짜의 승인 상태 그대로)
                var ended = new Session(id, session.member, session.agency, session.rank, day);
                ended.record = record;
                payDue(ended);
            }
        }, () -> {
            plugin.getLogger().warning("[공무직] 근무 시간을 저장하지 못해 다시 시도합니다: " + id + " +" + seconds + "s");
            if (day.equals(session.day)) {
                session.pending += seconds;
            }
        });
    }

    private void payDue(Session session) {
        var duty = session.agency.duty().orElse(null);
        if (duty == null || session.paying || !gate.accepting()) {
            return;
        }
        int payable = duty.payableHours(session.record.workedSeconds(), session.overtimeAllowed(), hourSeconds());
        if (session.record.paidHours() >= payable) {
            return;
        }
        int hour = session.record.paidHours() + 1;
        var pay = duty.pay(duty.gross(hour, session.rank));
        var day = session.day;
        var id = session.id;
        var fund = duty.fundAccount();
        var ref = "civil:" + id + ":" + day + ":" + hour;
        var note = session.agency.id() + " " + session.rank.code() + " " + day + " " + hour + "시간째";
        session.paying = true;
        session.payingRef = ref;
        // 종료 직전이면 결과 콜백이 버려질 수 있다: 시작 로그와 완료 로그("급여:")를 ref로 대조한다 (QA)
        plugin.getLogger().info("[공무직] 급여 처리 시작: " + ref + ", 세전 " + pay.gross() + ", 지급 " + pay.net());
        tasks.run(id, connection -> JdbcTransaction.run(connection, c -> {
            long now = System.currentTimeMillis();
            if (!storage.markPaid(c, id, day, hour, now)) {
                return null; // 이미 다른 곳에서 지급했다
            }
            var out = treasury.withdraw(c, fund, pay.gross(), Kind.WITHDRAW, ref, "civil", note, now);
            if (!out.applied()) {
                throw new SQLException("공금 출금이 반영되지 않았습니다: " + out.outcome());
            }
            if (pay.tax() > 0) {
                treasury.deposit(c, TreasuryTypes.STATE, pay.tax(), Kind.DEPOSIT, ref + ":tax", "civil", "급여 세금 " + note, now);
            }
            return out;
        }), out -> {
            session.paying = false;
            session.payingRef = null;
            if (out == null) {
                plugin.getLogger().warning("[공무직] 이미 지급 표시된 시간이라 건너뜀: " + ref);
                return;
            }
            if (day.equals(session.day)) {
                session.record = new WorkDay(session.record.workedSeconds(), hour, session.record.overtimeApproved());
            }
            alerts.changed(fund, out.balanceAfter(), -pay.gross());
            deposit(session, id, ref, pay, fund, hour);
            payDue(session); // 승인 뒤 밀린 시간이 있으면 이어서
        }, () -> {
            session.paying = false;
            session.payingRef = null;
            plugin.getLogger().warning("[공무직] 급여를 처리하지 못했습니다(다음 저장 때 다시 시도): " + ref);
        });
    }

    private void deposit(Session session, UUID id, String ref, CivilRules.Pay pay, String fund, int hour) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        var offline = plugin.getServer().getOfflinePlayer(id);
        if (registration == null || !LedgerHook.of(plugin).move(id, LedgerKind.WAGE_CIVIL, pay.net(), null, ref,
                () -> registration.getProvider().depositPlayer(offline, pay.net()).transactionSuccess())) {
            refund(id, ref, pay, fund);
            return;
        }
        plugin.getLogger().info("[공무직] 급여: player=" + id + ", " + ref + ", 세전 " + pay.gross() + ", 세금 " + pay.tax()
                + ", 지급 " + pay.net());
        notify(id, messages.get("civil.paid", "hour", hour, "unit", CivilRules.hourLabel(hourSeconds()),
                "net", String.format("%,d", pay.net()),
                "tax", String.format("%,d", pay.tax()), "agency", session.agency.name()));
    }

    private void refund(UUID id, String ref, CivilRules.Pay pay, String fund) {
        tasks.run(id, connection -> JdbcTransaction.run(connection, c -> {
            long now = System.currentTimeMillis();
            treasury.deposit(c, fund, pay.gross(), Kind.DEPOSIT, ref + ":refund", "civil", "급여 지급 실패 반환", now);
            if (pay.tax() > 0) {
                treasury.withdraw(c, TreasuryTypes.STATE, pay.tax(), Kind.WITHDRAW, ref + ":tax-refund", "civil",
                        "급여 지급 실패 세금 반환", now);
            }
            return null;
        }), ignored -> plugin.getLogger().severe("[공무직] 지갑 입금 실패: 공금·세금은 되돌렸고 이 시간은 지급 표시가 남아 있습니다. "
                + "수동 지급 필요: " + ref + " 지급액 " + pay.net()),
                () -> plugin.getLogger().severe("[공무직] 지갑 입금 실패 후 공금 반환도 실패, 수동 보정 필요: " + ref + " 세전 "
                        + pay.gross()));
        notify(id, messages.get("civil.pay-failed"));
    }

    private void notify(UUID id, Component message) {
        var player = plugin.getServer().getPlayer(id);
        if (player != null) {
            messages.tell(player, message);
        }
    }

    // ---- 권한·물품 ----

    private void applyPermissions(Session session, Player player) {
        if (session.attachment == null) {
            session.attachment = player.addAttachment(plugin);
        }
        var base = NODE + session.agency.id();
        session.attachment.setPermission(base, true);
        session.attachment.setPermission(base + "." + session.rank.code(), true);
        session.attachment.setPermission(base + ".duty", session.working());
        player.recalculatePermissions();
    }

    private void clearPermissions(Session session) {
        if (session.attachment != null) {
            try {
                session.attachment.remove();
            } catch (IllegalArgumentException alreadyGone) {
                // 접속 종료로 이미 떨어졌다
            }
            session.attachment = null;
        }
    }

    /**
     * 기관 전용 물품을 인벤토리(장비·보조 손 포함)와 장비창에서 없앤다 (시청 기획서: 퇴근 시 소지·착용분 소멸). 기관 창고로 돌려주지
     * 않는다(의료대원 타.④). {@code head}는 지금 그 기관의 기관장인지: 기관이 {@code head-keeps-items}면 없애지 않는다.
     */
    private void removeItems(Player player, Agency agency, boolean head) {
        removeItems(player, agency.duty().map(duty -> duty.itemsToRemove(head)).orElse(List.of()));
    }

    /** 해임·기관 이동(접속 종료 중 포함) 뒤 옛 기관 물품 회수: 기관장이라 근무 밖에서도 가지고 있던 물품까지 (QA 16e6701). */
    private void removeFormerAgencyItems(Player player, String currentAgency) {
        removeItems(player, rules.formerAgencyItems(currentAgency));
    }

    private void removeItems(Player player, java.util.Collection<String> items) {
        if (items.isEmpty()) {
            return;
        }
        int removed = 0;
        var cursor = player.getItemOnCursor();
        if (!cursor.isEmpty() && items.contains(CustomItems.id(cursor))) {
            removed += cursor.getAmount();
            player.setItemOnCursor(null);
        }
        var top = player.getOpenInventory().getTopInventory();
        if (TEMPORARY.contains(top.getType())) { // 닫으면 인벤토리로 돌아온다
            removed += removeFrom(top, items);
        }
        removed += wornRemover.applyAsInt(player, items);
        removed += removeFrom(player.getInventory(), items);
        if (removed > 0) {
            messages.tell(player, "civil.items-removed", "count", removed);
            plugin.getLogger().info("[공무직] 퇴근 물품 회수: " + player.getName() + " " + removed + "개");
        }
    }

    private static final java.util.Set<org.bukkit.event.inventory.InventoryType> TEMPORARY = java.util.EnumSet.of(
            org.bukkit.event.inventory.InventoryType.CRAFTING, org.bukkit.event.inventory.InventoryType.WORKBENCH,
            org.bukkit.event.inventory.InventoryType.ANVIL, org.bukkit.event.inventory.InventoryType.SMITHING,
            org.bukkit.event.inventory.InventoryType.STONECUTTER, org.bukkit.event.inventory.InventoryType.GRINDSTONE,
            org.bukkit.event.inventory.InventoryType.ENCHANTING, org.bukkit.event.inventory.InventoryType.LOOM,
            org.bukkit.event.inventory.InventoryType.CARTOGRAPHY);

    private static int removeFrom(org.bukkit.inventory.Inventory inventory, java.util.Collection<String> items) {
        var contents = inventory.getContents();
        int removed = 0;
        for (int slot = 0; slot < contents.length; slot++) {
            var item = contents[slot];
            if (item != null && !item.isEmpty() && items.contains(CustomItems.id(item))) {
                removed += item.getAmount();
                inventory.setItem(slot, null);
            }
        }
        return removed;
    }
}
