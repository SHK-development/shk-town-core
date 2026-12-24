package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.config.medical.MedicalConfig;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.medical.EmergencyCalls.Call;
import kr.shkworld.shktown.core.medical.MedicalFees;
import kr.shkworld.shktown.core.medical.Treatments;
import kr.shkworld.shktown.core.medical.Treatments.Treatment;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.message.ProgressBar;
import kr.shkworld.shktown.service.health.HealthService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Level;

/**
 * 일반 치료 (의료대원 기획서 자, docs/specs/public/medical.md MEDICAL-REQ-010·011·020). 출근한 구급대원이 [의료] 주사기를
 * 들고 기절하지 않은 플레이어를 우클릭하면 제안이 열린다(10초 유효). 환자가 {@code /구급 치료수락}하면 그때 체력으로 치료비를
 * 다시 정해 보관 결제하고 5초 치료한다. 치료 중 환자는 제자리에 묶이고, 구급대원이 움직이거나 환자가 피해를 받거나 둘 중
 * 하나가 나가면 취소하고 전액 돌려준다. 끝나면 체력 100%, 주사기 1개 소모, 치료비를 구급대원 몫과 중앙 국고로 나눈다.
 *
 * <p>치료비는 119 응급구조와 같은 영수증·보관·환불 방식이다({@link RescuePayments}, 거래 유형
 * {@link RescuePaymentService#TREATMENT_TX_TYPE}). 서버가 치료 중에 꺼지면 다음 기동 복구가 돌려준다.
 */
public final class MedicalTreatments implements Listener {
    private static final long TICKS = 5L;

    private final JavaPlugin plugin;
    private volatile MedicalConfig.Treatment config;
    private volatile MedicalFees fees;
    private final HealthService health;
    private final RescuePayments payments;
    private final Messages messages;
    private final Predicate<Player> activeMedic;
    private final Treatments treatments;
    /** 치료를 시작한 위치 (구급대원·환자). 메인 스레드에서만. */
    private final Map<UUID, Location> anchors = new HashMap<>();

    public MedicalTreatments(JavaPlugin plugin, MedicalConfig config, HealthService health, RescuePayments payments,
                             Messages messages, Predicate<Player> activeMedic) {
        this.plugin = plugin;
        this.config = config.treatment();
        this.fees = config.fees();
        this.health = health;
        this.payments = payments;
        this.messages = messages;
        this.activeMedic = activeMedic;
        this.treatments = new Treatments(this.config.offerMillis());
    }

    /** 다음 제안·수락부터 새 치료비를 쓴다. 이미 결제한 치료는 결제한 금액으로 끝난다. 메인 스레드. */
    public void reload(MedicalConfig next) {
        config = next.treatment();
        fees = next.fees();
        treatments.offerMillis(config.offerMillis());
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICKS, TICKS);
    }

    /** 서버 정지: 메모리 상태만 버린다. 보관 중인 치료비는 응급구조와 같이 다음 기동 복구가 돌려준다. */
    public void close() {
        for (var treatment : treatments.treatments()) {
            treatments.end(treatment.medic());
        }
        anchors.clear();
    }

    // ---------------------------------------------------------------- 제안

    /** 환자에게 쓰는 물건인가. */
    public boolean uses(String itemId) {
        return config.syringeItem().equals(itemId);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof Player target)) {
            return;
        }
        var medic = event.getPlayer();
        if (!config.syringeItem().equals(CustomItems.id(medic.getInventory().getItemInMainHand()))) {
            return;
        }
        event.setCancelled(true);
        if (!activeMedic.test(medic)) {
            medic.sendActionBar(messages.get("medical.not-medic"));
            return;
        }
        if (health.isFainted(target.getUniqueId())) {
            medic.sendActionBar(messages.get("medical.treatment-fainted"));
            return;
        }
        if (health.percent(target.getUniqueId()) >= 100) {
            medic.sendActionBar(messages.get("medical.treatment-full", "target", target.getName()));
            return;
        }
        if (!payments.available()) {
            medic.sendActionBar(messages.get("medical.treatment-unavailable"));
            return;
        }
        long now = System.currentTimeMillis();
        var previous = treatments.offerFor(target.getUniqueId(), now);
        var offered = treatments.offer(medic.getUniqueId(), target.getUniqueId(), now);
        switch (offered) {
            case ALREADY_OFFERED -> { } // 우클릭을 누르고 있으면 몇 틱마다 다시 들어온다: 제안·화면을 다시 보내지 않는다
            case MEDIC_BUSY -> medic.sendActionBar(messages.get("medical.treatment-medic-busy"));
            case TARGET_BUSY -> medic.sendActionBar(messages.get("medical.treatment-target-busy",
                    "target", target.getName()));
            case OFFERED -> {
                previous.filter(offer -> !offer.medic().equals(medic.getUniqueId()))
                        .ifPresent(offer -> send(offer.medic(), messages.get("medical.treatment-offer-replaced",
                                "target", target.getName())));
                sendOffer(medic, target);
            }
        }
    }

    private void sendOffer(Player medic, Player target) {
        var split = fees.treatment(health.percent(target.getUniqueId()));
        long seconds = config.offerMillis() / 1000;
        messages.send(medic, "medical.treatment-offered", "target", target.getName(),
                "fee", won(split.total()), "seconds", seconds);
        // 문구의 click 태그 인자에는 자리표시자가 들어가지 않아 버튼은 코드로 만든다
        var accept = messages.get("medical.treatment-button-accept")
                .clickEvent(ClickEvent.runCommand("/구급 치료수락"));
        var reject = messages.get("medical.treatment-button-reject")
                .clickEvent(ClickEvent.runCommand("/구급 치료거절"));
        messages.tell(target, "medical.treatment-offer", "medic", medic.getName(),
                "hp", (int) Math.floor(health.percent(target.getUniqueId())), "fee", won(split.total()),
                "heal", config.millis() / 1000, "seconds", seconds, "accept", accept, "reject", reject);
        var server = plugin.getServer();
        for (var command : config.offerCommands()) {
            server.dispatchCommand(server.getConsoleSender(), command.replace("{player}", target.getName()));
        }
    }

    // ---------------------------------------------------------------- 수락·거절

    /** {@code /구급 치료수락}: 지금 체력으로 치료비를 다시 정해 보관 결제하고, 결제되면 치료를 시작한다. */
    public void accept(Player target) {
        var id = target.getUniqueId();
        long now = System.currentTimeMillis();
        var offer = treatments.offerFor(id, now);
        if (offer.isEmpty()) {
            messages.send(target, "medical.treatment-no-offer");
            return;
        }
        var medic = plugin.getServer().getPlayer(offer.get().medic());
        String problem = problem(medic, target);
        if (problem != null) {
            treatments.withdraw(id);
            messages.send(target, problem);
            return;
        }
        if (health.percent(id) >= 100) { // 제안 뒤 다른 방법으로 회복했다
            treatments.withdraw(id);
            messages.send(target, "medical.treatment-full-now");
            send(offer.get().medic(), messages.get("medical.treatment-full", "target", target.getName()));
            return;
        }
        if (!payments.available()) {
            messages.send(target, "medical.treatment-unavailable");
            return;
        }
        if (treatments.accept(id, now).isEmpty()) {
            messages.send(target, "medical.treatment-medic-busy-now"); // 그사이 다른 치료를 시작했다
            return;
        }
        var split = fees.treatment(health.percent(id)); // 수락 때 다시 판정한다 (REQ-020)
        var medicId = medic.getUniqueId();
        payments.prepay(id, id, split.total(), prepaid -> {
            switch (prepaid) {
                case RescuePayments.Prepaid.Paid paid -> started(id, medicId, split);
                case RescuePayments.Prepaid.Insufficient ignored -> {
                    treatments.abandon(id);
                    send(id, messages.get("medical.treatment-no-money", "fee", won(split.total())));
                    send(medicId, messages.get("medical.treatment-declined", "target", target.getName()));
                }
                case RescuePayments.Prepaid.Failed failed -> {
                    treatments.abandon(id);
                    plugin.getLogger().warning("[치료] 치료비 결제 실패: " + id + " " + failed.reason());
                    send(id, messages.get("medical.payment-failed-treatment"));
                    send(medicId, messages.get("medical.treatment-declined", "target", target.getName()));
                }
            }
        });
    }

    /** {@code /구급 치료거절}. */
    public void reject(Player target) {
        var offer = treatments.withdraw(target.getUniqueId());
        if (offer.isEmpty()) {
            messages.send(target, "medical.treatment-no-offer");
            return;
        }
        messages.send(target, "medical.treatment-rejected");
        send(offer.get().medic(), messages.get("medical.treatment-declined", "target", target.getName()));
    }

    /** 결제됐다. 그사이 상황이 바뀌었으면 시작하지 않고 바로 돌려준다. */
    private void started(UUID targetId, UUID medicId, MedicalFees.Split split) {
        var treatment = treatments.start(targetId, split, System.currentTimeMillis());
        var target = plugin.getServer().getPlayer(targetId);
        var medic = plugin.getServer().getPlayer(medicId);
        String problem = target == null ? "medical.treatment-cancelled" : problem(medic, target);
        if (problem != null) {
            cancel(treatment, problem);
            return;
        }
        anchors.put(medicId, medic.getLocation());
        anchors.put(targetId, target.getLocation());
        long seconds = config.millis() / 1000;
        messages.send(medic, "medical.treatment-start", "target", target.getName(), "seconds", seconds);
        messages.tell(target, "medical.treatment-start-target", "medic", medic.getName(),
                "fee", won(split.total()), "seconds", seconds);
    }

    /** 치료를 할 수 없는 이유의 문구 키. 할 수 있으면 null. */
    private String problem(Player medic, Player target) {
        if (medic == null || !activeMedic.test(medic) || health.isFainted(medic.getUniqueId())) {
            return "medical.treatment-medic-gone";
        }
        if (health.isFainted(target.getUniqueId())) {
            return "medical.treatment-fainted-target";
        }
        if (!near(medic, target)) {
            return "medical.treatment-too-far";
        }
        if (CustomItems.count(medic, config.syringeItem()) < 1) {
            return "medical.treatment-no-syringe";
        }
        return null;
    }

    // ---------------------------------------------------------------- 진행

    private void tick() {
        try {
            watch();
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "[치료] 상태 감시 실패", e);
        }
    }

    private void watch() {
        long now = System.currentTimeMillis();
        for (var offer : treatments.expire(now)) {
            send(offer.target(), messages.get("medical.treatment-offer-expired"));
            send(offer.medic(), messages.get("medical.treatment-offer-expired-medic"));
        }
        for (var treatment : treatments.treatments()) {
            var medic = plugin.getServer().getPlayer(treatment.medic());
            var target = plugin.getServer().getPlayer(treatment.target());
            String problem = target == null ? "medical.treatment-cancelled" : problem(medic, target);
            if (problem == null && moved(medic)) {
                problem = "medical.treatment-cancelled-moved";
            }
            if (problem != null) {
                cancel(treatment, problem);
            } else if (now - treatment.startedAt() >= config.millis()) {
                complete(medic, target, treatment);
            } else {
                long passed = now - treatment.startedAt();
                var bar = messages.get("medical.treatment-bar", "bar", ProgressBar.of((double) passed / config.millis()),
                        "seconds", (config.millis() - passed + 999) / 1000);
                medic.sendActionBar(bar);
                target.sendActionBar(bar);
            }
        }
    }

    private void complete(Player medic, Player target, Treatment treatment) {
        treatments.end(treatment.medic());
        anchors.remove(treatment.medic());
        anchors.remove(treatment.target());
        if (!health.healFully(target)) {
            refund(treatment, "medical.treatment-fainted-target");
            return;
        }
        CustomItems.take(medic, new HashMap<>(Map.of(config.syringeItem(), 1)));
        payments.settle(call(treatment), treatment.medic(), treatment.split());
        plugin.getLogger().info("[치료] 완료: " + medic.getName() + " → " + target.getName() + " "
                + treatment.split().total() + "원");
        messages.send(medic, "medical.treated-medic", "target", target.getName(),
                "share", won(treatment.split().medic()));
        messages.tell(target, "medical.treated", "medic", medic.getName(),
                "fee", won(treatment.split().total()));
    }

    /** 치료 취소: 주사기 소모 없음, 치료비 전액 환불. */
    private void cancel(Treatment treatment, String reasonKey) {
        treatments.end(treatment.medic());
        anchors.remove(treatment.medic());
        anchors.remove(treatment.target());
        refund(treatment, reasonKey);
    }

    private void refund(Treatment treatment, String reasonKey) {
        plugin.getLogger().info("[치료] 취소(" + reasonKey + "): " + treatment.medic() + " → " + treatment.target());
        try {
            payments.refund(call(treatment));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "[치료] 환불 실패(관리자 확인): " + treatment, e);
        }
        send(treatment.medic(), messages.get(reasonKey));
        send(treatment.target(), messages.get(reasonKey));
    }

    /** 결제 계층은 대상(환자)으로 보관분을 찾는다. 낸 사람은 환자 본인이다. */
    private static Call call(Treatment treatment) {
        return new Call(treatment.target(), treatment.target(), treatment.target(), treatment.split().total(),
                treatment.startedAt(), treatment.medic());
    }

    // ---------------------------------------------------------------- 이동·피해·접속 종료

    /** 치료 중 환자는 제자리 (시선만 돌릴 수 있다). 구급대원 이동은 감시에서 취소한다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        var anchor = anchors.get(event.getPlayer().getUniqueId());
        if (anchor == null || !treatments.treatmentOf(event.getPlayer().getUniqueId()).isPresent()) {
            return;
        }
        var to = event.getTo();
        if (to.getX() != anchor.getX() || to.getY() != anchor.getY() || to.getZ() != anchor.getZ()) {
            var held = anchor.clone();
            held.setYaw(to.getYaw());
            held.setPitch(to.getPitch());
            event.setTo(held);
        }
    }

    /**
     * 치료 중 순간이동: 환자는 제자리(onMove가 돌려놓는 자리) 밖으로, 구급대원은 허용 거리 밖으로 옮겨지면 취소·환불한다.
     * 순간이동 이벤트는 이동 이벤트와 따로 오므로 onMove로는 막지 못한다. 실제로 옮겨질 때만 본다(MONITOR).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        var id = event.getPlayer().getUniqueId();
        var anchor = anchors.get(id);
        var treatment = treatments.treatment(id);
        if (anchor == null || treatment.isEmpty()) {
            return;
        }
        double allowed = treatment.get().medic().equals(id) ? config.moveTolerance() : 0.01;
        var to = event.getTo();
        if (!anchor.getWorld().equals(to.getWorld()) || anchor.distanceSquared(to) > allowed * allowed) {
            cancel(treatment.get(), "medical.treatment-cancelled-teleport");
        }
    }

    /** 환자 피격 시 취소. 가상 체력은 HIGHEST에서 바닐라 피해를 0으로 바꾸므로 그 전에 본다. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && event.getFinalDamage() > 0) {
            treatments.treatmentOf(player.getUniqueId()).ifPresent(t -> cancel(t, "medical.treatment-cancelled-hurt"));
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onQuit(PlayerQuitEvent event) {
        if (plugin.getServer().isStopping()) {
            return; // 서버 정지는 close()와 기동 복구가 맡는다
        }
        var id = event.getPlayer().getUniqueId();
        treatments.treatment(id).ifPresent(t -> cancel(t, "medical.treatment-cancelled"));
        for (var offer : treatments.forget(id)) {
            send(offer.medic().equals(id) ? offer.target() : offer.medic(),
                    messages.get("medical.treatment-offer-gone"));
        }
    }

    private boolean moved(Player medic) {
        var anchor = anchors.get(medic.getUniqueId());
        var at = medic.getLocation();
        return anchor == null || !anchor.getWorld().equals(at.getWorld())
                || anchor.distanceSquared(at) > config.moveTolerance() * config.moveTolerance();
    }

    private boolean near(Player medic, Player target) {
        return medic.getWorld().equals(target.getWorld())
                && medic.getLocation().distanceSquared(target.getLocation()) <= config.maxDistance() * config.maxDistance();
    }

    // ---------------------------------------------------------------- 치료 제안 화면 값 (REQ-020)

    /**
     * {@code %shktown_ems_offer_*%} (UI/UX 치료 제안 화면 이름 그대로): {@code from}(제안한 구급대원),
     * {@code hp}(지금 체력 %, 정수), {@code cost}(지금 체력 기준 치료비, 쉼표), {@code enough}(true/false, Vault 잔액),
     * {@code heal_seconds}, {@code valid}(남은 유효 초). 받은 제안이 없으면 모두 빈 값. 메인 스레드 전용.
     */
    public String placeholder(UUID viewer, String key) {
        if (!plugin.getServer().isPrimaryThread() || !key.startsWith("ems_offer_")) {
            return "";
        }
        long now = System.currentTimeMillis();
        var offer = treatments.offerFor(viewer, now);
        if (offer.isEmpty()) {
            return "";
        }
        long cost = fees.treatment(health.percent(viewer)).total();
        return switch (key.substring("ems_offer_".length())) {
            case "from" -> {
                var medic = plugin.getServer().getOfflinePlayer(offer.get().medic()).getName();
                yield medic == null ? "" : medic;
            }
            case "hp" -> String.valueOf((int) Math.floor(health.percent(viewer)));
            case "cost" -> won(cost);
            case "cost_raw" -> String.valueOf(cost);
            case "enough" -> String.valueOf(balance(viewer) >= cost);
            case "heal_seconds" -> String.valueOf(config.millis() / 1000);
            case "valid" -> String.valueOf(Math.max(0, (offer.get().createdAt() + config.offerMillis() - now + 999) / 1000));
            default -> "";
        };
    }

    private double balance(UUID player) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return registration == null ? 0 : registration.getProvider().getBalance(plugin.getServer().getOfflinePlayer(player));
    }

    private void send(UUID player, Component message) {
        var online = plugin.getServer().getPlayer(player);
        if (online != null) {
            messages.tell(online, message);
        }
    }

    private static String won(long amount) {
        return Won.format(amount);
    }
}
