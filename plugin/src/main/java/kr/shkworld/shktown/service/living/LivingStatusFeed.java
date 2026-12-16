package kr.shkworld.shktown.service.living;

import java.time.LocalDate;
import java.util.UUID;
import java.util.logging.Level;
import javax.sql.DataSource;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** {@link LivingStatus}를 {@link StatusCache}로 감싸 서버에 연결한다: 접속 시 미리 읽고, 나가면 버린다. */
public final class LivingStatusFeed implements Listener {
    static final String PREFIX = "status_";
    private static final long WARN_MILLIS = 60_000;

    private static final String PROMO = "_promo";
    /** 라이센스 수첩 승급 값 (LICENSE-REQ-032): {@code <id>_promote}, {@code <id>_promote_state}, {@code <id>_promote_xp} 등. */
    private static final String PROMOTE = "_promote";
    /** 가방에 있는 도축 입장권 수 (구매자 무관, POL-069) (`%shktown_status_skinning_tickets%`). */
    private static final String TICKETS = "skinning_tickets";

    private final JavaPlugin plugin;
    private final LivingStatus status;
    private final StatusCache cache;
    private final PromotionChecklist checklist;
    private final MainThreadText promotions;

    private LivingStatusFeed(JavaPlugin plugin, LivingStatus status, StatusCache cache, Messages messages) {
        this.plugin = plugin;
        this.status = status;
        this.cache = cache;
        var server = plugin.getServer();
        this.promotions = new MainThreadText(server::isPrimaryThread,
                task -> server.getScheduler().runTask(plugin, task), System::currentTimeMillis);
        // 메뉴 lore는 § 색 코드 문자열을 받는다.
        this.checklist = new PromotionChecklist((key, pairs) ->
                LegacyComponentSerializer.legacySection().serialize(messages.get(key, pairs)));
    }

    /** 메인 스레드에서 한 번 부른다. */
    public static LivingStatusFeed start(JavaPlugin plugin, DataSource source, LivingStatus status, ServiceGate gate,
                                         Messages messages) {
        var server = plugin.getServer();
        var warned = new java.util.concurrent.atomic.AtomicLong();
        var cache = new StatusCache(id -> {
            try (var connection = source.getConnection()) {
                return status.read(connection, id, LocalDate::now);
            }
        }, task -> {
            // 종료 중에는 새로 읽지 않는다.
            if (!plugin.isEnabled() || !gate.accepting()) {
                throw new java.util.concurrent.RejectedExecutionException("종료 중");
            }
            server.getScheduler().runTaskAsynchronously(plugin, task);
        }, System::currentTimeMillis, error -> {
            long now = System.currentTimeMillis();
            long last = warned.get();
            if (!(error instanceof java.util.concurrent.RejectedExecutionException)
                    && now - last >= WARN_MILLIS && warned.compareAndSet(last, now)) {
                plugin.getLogger().log(Level.WARNING, "메뉴 상태를 읽지 못했습니다.", error);
            }
        });
        var feed = new LivingStatusFeed(plugin, status, cache, messages);
        server.getPluginManager().registerEvents(feed, plugin);
        server.getOnlinePlayers().forEach(player -> cache.join(player.getUniqueId()));
        return feed;
    }

    String text(UUID player, String key) {
        if (key.endsWith(PROMO)) {
            return promotions.text(player, key, () -> promotion(player, key.substring(0, key.length() - PROMO.length())));
        }
        int promote = key.indexOf(PROMOTE);
        if (promote > 0) {
            return promotions.text(player, key, () -> notebook(player, key.substring(0, promote), key.substring(promote + 1)));
        }
        if (key.equals(TICKETS)) {
            // 보유 입장권은 DB가 아니라 가방의 아이템이다 (2026-12-16부터 구매자와 무관하게 모두 센다, POL-069)
            return promotions.text(player, key, () -> {
                var online = plugin.getServer().getPlayer(player);
                return online == null ? StatusCache.UNKNOWN : String.valueOf(SlaughterTickets.owned(online));
            });
        }
        // 거래 진행 중: 원시 상태는 pending, 안내 문구는 "처리 중" (그 밖의 값은 거래 전 값 유지)
        if (cache.busy(player)) {
            if (key.endsWith(LivingStatus.STATE)) {
                return LivingStatus.PENDING;
            }
            if (key.endsWith(LivingStatus.ACTION)) {
                return status.pendingAction();
            }
        }
        return cache.text(player, key);
    }

    /** 승급 버튼의 조건 목록. 경험치·등급은 캐시에서, 잔액·재료는 지금 인벤토리에서 읽는다 (메인 스레드에서 실행). */
    private String promotion(UUID id, String license) {
        var job = status.job(license);
        if (job == null || job.rules().isEmpty()) {
            return StatusCache.UNKNOWN;
        }
        var grade = cache.text(id, license + "_grade_raw");
        var player = plugin.getServer().getPlayer(id);
        if (player == null || grade.equals(StatusCache.LOADING)) {
            return StatusCache.LOADING;
        }
        if (grade.equals(StatusCache.UNKNOWN)) {
            return checklist.noLicense();
        }
        int current = Integer.parseInt(grade);
        var label = job.gradeLabel();
        return checklist.render(label.apply(current), current > 1 ? label.apply(current - 1) : "",
                evaluate(player, job, current, license));
    }

    /** 라이센스 수첩 값 하나 (LICENSE-REQ-032). 메인 스레드에서 실행. */
    private String notebook(UUID id, String license, String field) {
        var job = status.job(license);
        if (job == null || job.rules().isEmpty()) {
            return StatusCache.UNKNOWN;
        }
        var grade = cache.text(id, license + "_grade_raw");
        var player = plugin.getServer().getPlayer(id);
        if (player == null || grade.equals(StatusCache.LOADING)) {
            return StatusCache.LOADING;
        }
        var evaluation = grade.equals(StatusCache.UNKNOWN) ? null
                : evaluate(player, job, Integer.parseInt(grade), license);
        var value = checklist.notebook(field, evaluation);
        return value == null ? StatusCache.UNKNOWN : value;
    }

    private PromotionChecklist.Evaluation evaluate(org.bukkit.entity.Player player, LivingStatus.Job job, int grade,
                                                   String license) {
        int xp = Integer.parseInt(cache.text(player.getUniqueId(), license + "_xp_raw"));
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        Double balance = registration == null ? null : registration.getProvider().getBalance(player);
        var contents = player.getInventory().getStorageContents();
        return PromotionChecklist.evaluate(xp, job.rules().get(grade), balance, material -> {
            int count = 0;
            for (var stack : contents) {
                if (material.equals(CustomItems.id(stack))) {
                    count += stack.getAmount();
                }
            }
            return count;
        }, LivingStatusFeed::itemName);
    }

    private static String itemName(String id) {
        try {
            return PlainTextComponentSerializer.plainText().serialize(CustomItems.create(id, 1).effectiveName());
        } catch (IllegalStateException error) {
            return id;
        }
    }

    /** 라이센스 지급·구매·승급 직후 메뉴가 옛 등급을 보여 주지 않도록 바로 다시 읽는다 (CORE-08). */
    @EventHandler
    public void onGradeChanged(kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent event) {
        cache.invalidate(event.player());
    }

    /** 납품·입장권 구매 같은 거래의 시작·끝 (D2): 끝나면 바로 다시 읽어 메뉴가 이전 상태를 보여 주지 않게 한다. */
    @EventHandler
    public void onStatus(kr.shkworld.shktown.listener.living.PlayerStatusEvent event) {
        if (event.phase() == kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.BEGIN) {
            cache.begin(event.player());
        } else {
            cache.end(event.player());
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        cache.join(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cache.quit(event.getPlayer().getUniqueId());
        promotions.forget(event.getPlayer().getUniqueId());
    }
}
