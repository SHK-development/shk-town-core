package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.config.medical.MedicalConfig;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.medical.EmergencyCalls;
import kr.shkworld.shktown.core.medical.EmergencyCalls.Call;
import kr.shkworld.shktown.core.medical.EmergencyCalls.Closed;
import kr.shkworld.shktown.core.medical.EmergencyCalls.End;
import kr.shkworld.shktown.core.medical.MedicalFees;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.message.ProgressBar;
import kr.shkworld.shktown.service.civil.CivilService;
import kr.shkworld.shktown.service.health.HealthService;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 119 신고·출동·AED 응급구조 (의료대원 기획서 사·아, docs/specs/public/medical.md MEDICAL-REQ-001~009). 상태 규칙은
 * {@link EmergencyCalls}, 돈은 {@link RescuePayments}가 맡는다. 메인 스레드 전용.
 *
 * <p>담당 해제(퇴근·강제 퇴근·접속 종료·AFK)와 "활동 구급대원 없음"은 공무직 쪽 훅 없이 0.5초마다 근무 상태를 보고 판정한다.
 * 발광(MEDICAL-OPEN-002)은 아직 없고 담당자에게 좌표·거리만 보여 준다. 구조 횟수는 로그로만 남긴다(저장 위치 미정).
 */
public final class EmergencyDispatch implements Listener {
    private static final long TICKS = 10L;

    /** 진행 중인 AED 구조. */
    private record Rescue(UUID target, long startedAt) {}

    private final JavaPlugin plugin;
    private volatile MedicalConfig config;
    /** 신고마다 선결제한 때의 비용 분배. 도중에 비용 설정이 바뀌어도 받은 돈과 나눠 줄 돈이 어긋나지 않는다. 메인 스레드에서만. */
    private final Map<UUID, MedicalFees.Split> splits = new HashMap<>();
    private final CivilService civil;
    private final HealthService health;
    private final RescuePayments payments;
    private final Messages messages;
    private final EmergencyCalls calls;
    private final Set<UUID> paying = new HashSet<>();
    private final Map<UUID, Rescue> rescues = new HashMap<>();

    public EmergencyDispatch(JavaPlugin plugin, MedicalConfig config, CivilService civil, HealthService health,
                             RescuePayments payments, Messages messages) {
        this.plugin = plugin;
        this.config = config;
        this.civil = civil;
        this.health = health;
        this.payments = payments;
        this.messages = messages;
        this.calls = new EmergencyCalls(config.rejectCooldownMillis());
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        health.emergencyCall(target -> report(target, target));
        health.faintDeath(this::targetDied);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICKS, TICKS);
    }

    /** 비용·시간·거리를 바꾼다. 이미 접수된 신고는 선결제한 금액으로 정산한다. 메인 스레드. */
    public void reload(MedicalConfig next) {
        calls.rejectCooldown(next.rejectCooldownMillis());
        config = next;
    }

    /**
     * 서버 정지: 메모리의 신고만 버린다. 보관 중인 선결제는 여기서 돌려주지 않는다 — 정지 중 비동기 환불은 끝나지 않을 수 있어,
     * 결제 쪽이 미종료 거래로 남겨 두고 다음 기동 때 환불한다 (QA L1 2026-12-17, 크래시와 같은 경로).
     */
    public void close() {
        for (var rescue : List.copyOf(rescues.keySet())) {
            cancelRescue(rescue, null);
        }
        int left = calls.closeAll(End.SERVER_STOPPED).size();
        if (left > 0) {
            plugin.getLogger().info("[119] 서버 정지: 남은 신고 " + left + "건은 다음 기동 때 환불");
        }
    }

    // ---------------------------------------------------------------- 신고

    /** 기절한 본인의 신고 (/119). 기절하지 않았으면 false. */
    public boolean reportSelf(Player player) {
        if (!health.isFainted(player.getUniqueId())) {
            return false;
        }
        report(player, player);
        return true;
    }

    /** 직접 신고(target == reporter, 기절 중 "119") 또는 대리 신고(/119 이름). */
    public void report(Player target, Player reporter) {
        var id = target.getUniqueId();
        if (!health.isFainted(id)) {
            messages.send(reporter, "medical.not-fainted", "target", target.getName());
            return;
        }
        if (!payments.available()) {
            messages.send(reporter, "medical.unavailable");
            return;
        }
        if (civil.active(config.agency()) == 0) {
            messages.send(reporter, "medical.no-medic");
            return;
        }
        long now = System.currentTimeMillis();
        switch (calls.canOpen(id, now)) {
            case ALREADY_OPEN -> {
                messages.send(reporter, "medical.already-reported", "target", target.getName());
                return;
            }
            case COOLDOWN -> {
                messages.send(reporter, "medical.cooldown", "seconds", (calls.cooldownLeft(id, now) + 999) / 1000);
                return;
            }
            case OPENED -> { }
        }
        if (!paying.add(id)) {
            messages.send(reporter, "medical.already-reported", "target", target.getName());
            return;
        }
        var reporterId = reporter.getUniqueId();
        var split = config.fees().rescue();
        long fee = split.total();
        payments.prepay(id, reporterId, fee, prepaid -> {
            paying.remove(id);
            switch (prepaid) {
                case RescuePayments.Prepaid.Paid paid -> opened(id, reporterId, paid.payer(), split);
                case RescuePayments.Prepaid.Insufficient ignored ->
                        send(reporterId, messages.get("medical.no-money", "fee", won(fee)));
                case RescuePayments.Prepaid.Failed failed -> {
                    plugin.getLogger().warning("[119] 선결제 실패: " + id + " " + failed.reason());
                    send(reporterId, messages.get("medical.payment-failed"));
                }
            }
        });
    }

    /** 선결제가 끝났다. 그사이 상황이 바뀌었으면(구조됨·사망·대원 없음) 신고를 열지 않고 바로 돌려준다. */
    private void opened(UUID target, UUID reporter, UUID payer, MedicalFees.Split split) {
        long fee = split.total();
        long now = System.currentTimeMillis();
        var player = plugin.getServer().getPlayer(target);
        boolean open = player != null && health.isFainted(target) && civil.active(config.agency()) > 0
                && calls.open(target, reporter, payer, fee, now) == EmergencyCalls.Opened.OPENED;
        if (!open) {
            payments.refund(new Call(target, reporter, payer, fee, now, null)); // 결과 안내는 결제 계층이 한다
            return;
        }
        splits.put(target, split);
        plugin.getLogger().info("[119] 신고: " + player.getName() + " 신고자 " + reporter + " 낸 사람 " + payer);
        send(target, messages.get("medical.reported", "fee", won(fee)));
        if (!reporter.equals(target)) {
            send(reporter, messages.get("medical.reported-proxy", "target", player.getName(), "fee", won(fee)));
        }
        broadcast(calls.call(target).orElseThrow());
    }

    /** 접수 알림: 활동 구급대원 전원에게 (사.③). 담당 해제 뒤 재전송에도 쓴다. */
    private void broadcast(Call call) {
        var target = plugin.getServer().getPlayer(call.target());
        if (target == null) {
            return;
        }
        var at = target.getLocation();
        long seconds = Math.max(0, health.faintRemainingMillis(call.target()) / 1000);
        // 문구의 click 태그 인자에는 자리표시자가 들어가지 않아 버튼은 코드로 만든다
        var accept = messages.get("medical.button-accept")
                .clickEvent(ClickEvent.runCommand("/119 수락 " + target.getName()));
        var reject = messages.get("medical.button-reject")
                .clickEvent(ClickEvent.runCommand("/119 거절 " + target.getName()));
        var text = messages.get("medical.call", "target", target.getName(), "x", at.getBlockX(), "y", at.getBlockY(),
                "z", at.getBlockZ(), "time", String.format("%d:%02d", seconds / 60, seconds % 60),
                "accept", accept, "reject", reject);
        for (var medic : medics()) {
            medic.sendMessage(text);
        }
    }

    // ---------------------------------------------------------------- 수락·거절

    public void accept(Player medic, Player target) {
        if (!activeMedic(medic)) {
            messages.send(medic, "medical.not-medic");
            return;
        }
        if (calls.assignedTo(medic.getUniqueId()).isPresent()) {
            messages.send(medic, "medical.already-assigned");
            return;
        }
        switch (calls.accept(target.getUniqueId(), medic.getUniqueId())) {
            case NO_CALL -> messages.send(medic, "medical.no-call", "target", target.getName());
            case TAKEN -> messages.send(medic, "medical.taken", "target", target.getName());
            case ACCEPTED -> {
                plugin.getLogger().info("[119] 수락: " + medic.getName() + " → " + target.getName());
                messages.send(medic, "medical.accepted", "target", target.getName());
                messages.tell(target, "medical.coming", "medic", medic.getName());
                var notice = messages.get("medical.taken-by", "target", target.getName(), "medic", medic.getName());
                for (var other : medics()) {
                    if (!other.equals(medic)) {
                        messages.tell(other, notice);
                    }
                }
            }
        }
    }

    /** 거절: 신고를 끝내고 전액 환불, 같은 대상 30초 재신고 대기 (사.⑤). 다른 대원이 맡은 신고는 거절할 수 없다. */
    public void reject(Player medic, Player target) {
        if (!activeMedic(medic)) {
            messages.send(medic, "medical.not-medic");
            return;
        }
        var call = calls.call(target.getUniqueId());
        if (call.isEmpty()) {
            messages.send(medic, "medical.no-call", "target", target.getName());
            return;
        }
        if (call.get().assigned() && !medic.getUniqueId().equals(call.get().assignee())) {
            messages.send(medic, "medical.taken", "target", target.getName());
            return;
        }
        cancelRescue(medic.getUniqueId(), null);
        calls.reject(target.getUniqueId(), System.currentTimeMillis()).ifPresent(closed -> {
            plugin.getLogger().info("[119] 거절: " + medic.getName() + " → " + target.getName());
            messages.send(medic, "medical.rejected", "target", target.getName());
            finish(closed);
        });
    }

    // ---------------------------------------------------------------- AED 응급구조

    /** 환자에게 쓰는 물건인가. */
    public boolean uses(String itemId) {
        return config.aedItem().equals(itemId);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Player target)) {
            return;
        }
        var medic = event.getPlayer();
        if (!config.aedItem().equals(CustomItems.id(medic.getInventory().getItemInMainHand()))) {
            return;
        }
        event.setCancelled(true);
        var call = calls.call(target.getUniqueId());
        if (call.isEmpty() || !medic.getUniqueId().equals(call.get().assignee()) || !activeMedic(medic)) {
            medic.sendActionBar(messages.get("medical.rescue-not-assigned"));
            return;
        }
        if (rescues.containsKey(medic.getUniqueId())) {
            return;
        }
        rescues.put(medic.getUniqueId(), new Rescue(target.getUniqueId(), System.currentTimeMillis()));
        health.pauseFaint(target.getUniqueId(), true);
        messages.send(medic, "medical.rescue-start", "seconds", config.rescueMillis() / 1000);
        messages.tell(target, "medical.rescue-start-target", "medic", medic.getName());
    }

    /** 구조 취소: 기절 시간 재개, AED 소모 없음 (아). reasonKey가 null이면 알리지 않는다. */
    private void cancelRescue(UUID medic, String reasonKey) {
        var rescue = rescues.remove(medic);
        if (rescue == null) {
            return;
        }
        health.pauseFaint(rescue.target(), false);
        if (reasonKey != null) {
            send(medic, messages.get(reasonKey));
            send(rescue.target(), messages.get(reasonKey));
        }
    }

    private boolean rescueValid(Player medic, Rescue rescue) {
        var target = plugin.getServer().getPlayer(rescue.target());
        return target != null && activeMedic(medic) && health.isFainted(rescue.target())
                && medic.getWorld().equals(target.getWorld())
                && medic.getLocation().distance(target.getLocation()) <= config.rescueMaxDistance()
                && calls.call(rescue.target()).map(call -> medic.getUniqueId().equals(call.assignee())).orElse(false);
    }

    private void completeRescue(Player medic, Rescue rescue) {
        var target = plugin.getServer().getPlayer(rescue.target());
        if (target == null || CustomItems.count(medic, config.aedItem()) < 1) {
            cancelRescue(medic.getUniqueId(), "medical.rescue-cancelled");
            return;
        }
        rescues.remove(medic.getUniqueId());
        if (!health.rescue(target, config.rescueHealthPercent())) {
            return;
        }
        CustomItems.take(medic, new HashMap<>(Map.of(config.aedItem(), 1)));
        var closed = calls.close(rescue.target(), End.RESCUED);
        var paid = splits.remove(rescue.target());
        var split = paid == null ? config.fees().rescue() : paid;
        closed.ifPresent(c -> payments.settle(c.call(), medic.getUniqueId(), split));
        plugin.getLogger().info("[119] 구조 성공(구조 횟수 +1): " + medic.getName() + " → " + target.getName());
        messages.send(medic, "medical.rescued-medic", "target", target.getName(),
                "share", won(split.medic()));
        messages.tell(target, "medical.rescued", "medic", medic.getName());
    }

    // ---------------------------------------------------------------- 상태 감시

    private void tick() {
        try {
            watch();
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "[119] 상태 감시 실패", e);
        }
    }

    private void watch() {
        long now = System.currentTimeMillis();
        for (var entry : List.copyOf(rescues.entrySet())) {
            var medic = plugin.getServer().getPlayer(entry.getKey());
            if (medic == null || !rescueValid(medic, entry.getValue())) {
                cancelRescue(entry.getKey(), "medical.rescue-cancelled");
            } else if (now - entry.getValue().startedAt() >= config.rescueMillis()) {
                completeRescue(medic, entry.getValue());
            } else {
                long passed = now - entry.getValue().startedAt();
                var bar = messages.get("medical.rescue-bar", "bar", ProgressBar.of((double) passed / config.rescueMillis()),
                        "seconds", (config.rescueMillis() - passed + 999) / 1000);
                medic.sendActionBar(bar);
                var target = plugin.getServer().getPlayer(entry.getValue().target());
                if (target != null) {
                    target.sendActionBar(bar); // 구조받는 동안은 기절 시간이 멈춰 HealthService가 기절 막대를 보내지 않는다
                }
            }
        }
        if (calls.size() == 0) {
            return;
        }
        if (civil.active(config.agency()) == 0) {
            calls.closeAll(End.NO_ACTIVE_MEDIC).forEach(this::finish); // 유예 끝 포함 (사.⑦)
            return;
        }
        calls.all().forEach(this::awake);
        var released = new java.util.ArrayList<Call>();
        for (var call : calls.assigned()) {
            var target = call.target();
            var medic = plugin.getServer().getPlayer(call.assignee());
            if (medic == null || !activeMedic(medic)) {
                cancelRescue(call.assignee(), "medical.rescue-cancelled");
                released.addAll(calls.release(call.assignee()));
                continue;
            }
            var player = plugin.getServer().getPlayer(target);
            if (player != null && !rescues.containsKey(medic.getUniqueId())) {
                var at = player.getLocation();
                String distance = medic.getWorld().equals(at.getWorld())
                        ? String.valueOf((int) medic.getLocation().distance(at)) : "?";
                medic.sendActionBar(messages.get("medical.track", "target", player.getName(), "x", at.getBlockX(),
                        "y", at.getBlockY(), "z", at.getBlockZ(), "distance", distance));
            }
        }
        for (var call : released) {
            plugin.getLogger().info("[119] 담당 해제·재전송: " + call.target());
            send(call.target(), messages.get("medical.released"));
            broadcast(call); // 사.⑥: 추가 비용·대기 없이 다른 대원에게
        }
    }

    /** 응급구조 밖의 경로(운영 명령·다른 구조)로 깨어났으면 신고를 끝내고 돌려준다 (사.⑦ "다른 구조"). */
    private void awake(Call call) {
        if (plugin.getServer().getPlayer(call.target()) != null && !health.isFainted(call.target())) {
            calls.close(call.target(), End.RESCUED_BY_OTHER).ifPresent(this::finish);
        }
    }

    private void targetDied(UUID target) {
        rescues.entrySet().stream().filter(e -> e.getValue().target().equals(target)).map(Map.Entry::getKey).toList()
                .forEach(medic -> cancelRescue(medic, null));
        calls.close(target, End.TARGET_DIED).ifPresent(this::finish);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onQuit(PlayerQuitEvent event) {
        if (plugin.getServer().isStopping()) {
            return; // 서버 정지는 사망이 아니다. 남은 신고는 close()와 기동 복구가 맡는다
        }
        var id = event.getPlayer().getUniqueId();
        cancelRescue(id, "medical.rescue-cancelled");
        targetDied(id); // 기절 중 접속 종료는 사망 (vitals 결정 ③). 신고가 없으면 아무것도 하지 않는다
    }

    /** 신고 종료 처리: 환불이면 낸 사람에게 돌려준다 (환불 결과 안내는 결제 계층이 한다). */
    private void finish(Closed closed) {
        splits.remove(closed.call().target());
        var call = closed.call();
        plugin.getLogger().info("[119] 종료: " + call.target() + " " + closed.reason() + (closed.refund() ? " 환불" : ""));
        if (closed.refund()) {
            try {
                payments.refund(call);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "[119] 환불 실패(관리자 확인): " + call, e);
            }
        }
        String key = switch (closed.reason()) {
            case REJECTED -> "medical.closed-rejected";
            case NO_ACTIVE_MEDIC -> "medical.closed-no-active-medic";
            case RESCUED_BY_OTHER -> "medical.closed-rescued-by-other";
            case TARGET_LEFT -> "medical.closed-target-left";
            case SERVER_STOPPED -> "medical.closed-server-stopped";
            case RESCUED, TARGET_DIED -> null; // 구조·사망은 각자 문구가 있다
        };
        if (key != null) {
            send(call.target(), messages.get(key));
        }
    }

    // ---------------------------------------------------------------- 폰 119 앱 값

    private static final int NEARBY = 3;

    /**
     * {@code %shktown_ems_*%} (UI/UX 폰 119 화면 제안 이름 그대로): {@code ems_nearby_count}(0~3),
     * {@code ems_nearby_<1..3>_name|_distance}(같은 월드에서 기절한 다른 사람, 가까운 순, 거리는 칸. 화면의 "신고" 버튼이
     * {@code /119 <이름>}으로 보낸다, MEDICAL-REQ-019), {@code ems_cost}(쉼표),
     * {@code ems_cost_raw}. 구급대원 접수 목록(UI/UX 화면, PM 승인 2026-12-21): {@code ems_case_count}(출근한 구급대원이
     * 아니면 빈 값, 접수 없으면 0), {@code ems_case_<n>_name|_pos|_state|_age}(오래된 순, 위치 {@code x, y, z}, 상태
     * {@code open|mine|taken}, 접수 뒤 경과 초). 메인 스레드 전용 상태를 읽으므로 비동기 호출에는 빈 값.
     */
    public String placeholder(UUID viewer, String key) {
        if (!plugin.getServer().isPrimaryThread()) {
            return "";
        }
        if (key.equals("ems_cost")) {
            return won(config.fees().rescueFee());
        }
        if (key.equals("ems_cost_raw")) {
            return String.valueOf(config.fees().rescueFee());
        }
        var player = plugin.getServer().getPlayer(viewer);
        if (player != null && key.startsWith("ems_case_")) {
            return caseValue(player, key.substring("ems_case_".length()));
        }
        if (!key.startsWith("ems_nearby_") || player == null) {
            return "";
        }
        var at = player.getLocation();
        var nearby = plugin.getServer().getOnlinePlayers().stream()
                .filter(p -> !p.getUniqueId().equals(viewer) && p.getWorld().equals(at.getWorld())
                        && health.isFainted(p.getUniqueId()))
                .sorted(java.util.Comparator.comparingDouble(p -> p.getLocation().distanceSquared(at)))
                .limit(NEARBY).toList();
        var rest = key.substring("ems_nearby_".length());
        if (rest.equals("count")) {
            return String.valueOf(nearby.size());
        }
        var parts = rest.split("_", 2);
        int index = index(parts, nearby.size());
        if (index < 0) {
            return "";
        }
        var fainted = nearby.get(index);
        return switch (parts[1]) {
            case "name" -> fainted.getName();
            case "distance" -> won((long) fainted.getLocation().distance(at));
            default -> "";
        };
    }

    private String caseValue(Player viewer, String rest) {
        if (!activeMedic(viewer)) {
            return "";
        }
        var board = calls.board();
        if (rest.equals("count")) {
            return String.valueOf(board.size());
        }
        var parts = rest.split("_", 2);
        int index = index(parts, board.size());
        if (index < 0) {
            return "";
        }
        var call = board.get(index);
        var target = plugin.getServer().getPlayer(call.target()); // 대상이 나가면 신고가 닫힌다(TARGET_LEFT)
        return switch (parts[1]) {
            case "name" -> target == null ? "" : target.getName();
            case "pos" -> target == null ? ""
                    : target.getLocation().getBlockX() + ", " + target.getLocation().getBlockY() + ", "
                            + target.getLocation().getBlockZ();
            case "state" -> EmergencyCalls.boardState(call, viewer.getUniqueId()).name().toLowerCase(java.util.Locale.ROOT);
            case "age" -> String.valueOf(Math.max(0, (System.currentTimeMillis() - call.createdAt()) / 1000));
            default -> "";
        };
    }

    /** {@code <n>_<field>}의 n(1부터)을 0부터의 위치로. 형식이 틀리거나 범위 밖이면 -1. */
    private static int index(String[] parts, int size) {
        if (parts.length != 2) {
            return -1;
        }
        try {
            int n = Integer.parseInt(parts[0]);
            return n >= 1 && n <= size ? n - 1 : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ---------------------------------------------------------------- 도움

    /** 출근한 구급대원인가 (일반 치료 제안도 같은 조건). */
    public boolean activeMedic(Player player) {
        return civil.session(player.getUniqueId())
                .filter(session -> session.agency().id().equals(config.agency()) && session.working() && !session.afk())
                .isPresent();
    }

    private List<Player> medics() {
        return plugin.getServer().getOnlinePlayers().stream().filter(this::activeMedic).map(p -> (Player) p).toList();
    }

    private void send(UUID player, net.kyori.adventure.text.Component message) {
        var online = plugin.getServer().getPlayer(player);
        if (online != null) {
            messages.tell(online, message);
        }
    }

    private static String won(long amount) {
        return Won.format(amount);
    }
}
