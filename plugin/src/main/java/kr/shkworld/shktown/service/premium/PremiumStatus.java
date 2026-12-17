package kr.shkworld.shktown.service.premium;

import kr.shkworld.shktown.core.premium.PremiumRemaining;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 접속자의 프리미엄 만료 시각 캐시 (premium.md). 접속 때 DB에서 읽고, 창고를 열 때와 운영 지급 때 새로 기억한다.
 * 창고 열기는 이 캐시를 믿지 않고 DB를 다시 읽는다. 상태 값({@code %shktown_premium_*%})과 다른 기능의 프리미엄 판정
 * (잠수 알바 최대 시간, PREMIUM-REQ-009)이 이것을 쓴다.
 */
public final class PremiumStatus implements Listener {
    private static final DateTimeFormatter UNTIL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final PremiumStorage storage;
    private final Messages messages;
    private final Clock clock;
    private final ZoneId zone;
    /** 접속자 → 만료 시각(밀리초). 프리미엄 기록이 없으면 0. 읽기 전이면 없음. */
    private final Map<UUID, Long> expiry = new ConcurrentHashMap<>();

    public PremiumStatus(JavaPlugin plugin, PlayerTasks tasks, PremiumStorage storage, Messages messages, Clock clock,
                         ZoneId zone) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.storage = storage;
        this.messages = messages;
        this.clock = clock;
        this.zone = zone;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(player -> load(player.getUniqueId()));
    }

    /** 지금 프리미엄인가. 접속 직후 아직 읽지 못했으면 false. */
    public boolean isPremium(UUID player) {
        var expires = expiry.get(player);
        return expires != null && expires > clock.millis();
    }

    /** DB에서 새로 읽은 만료 시각을 기억한다 (접속 중일 때만). */
    public void remember(UUID player, long expiresAt) {
        if (plugin.getServer().getPlayer(player) != null) {
            expiry.put(player, expiresAt);
        }
    }

    public long now() {
        return clock.millis();
    }

    /** 만료 일시 표시 (서버 시간대). */
    public String until(long expiresAt) {
        return UNTIL.format(Instant.ofEpochMilli(expiresAt).atZone(zone));
    }

    /** params 전체({@code premium_...}). 모르는 키는 null. 프리미엄이 아니면 남은 기간·만료 일시는 빈 값. */
    public String placeholder(OfflinePlayer player, String params) {
        var key = params.substring("premium_".length());
        boolean active = isPremium(player.getUniqueId());
        return switch (key) {
            case "active" -> String.valueOf(active);
            case "remaining" -> active ? remaining(expiry.get(player.getUniqueId())) : "";
            case "until" -> active ? until(expiry.get(player.getUniqueId())) : "";
            default -> null;
        };
    }

    private String remaining(long expiresAt) {
        var left = PremiumRemaining.of(Duration.ofMillis(expiresAt - clock.millis()));
        var key = left.days() > 0 ? "premium.remaining.days" : left.hours() > 0 ? "premium.remaining.hours"
                : "premium.remaining.minutes";
        return LegacyComponentSerializer.legacySection().serialize(messages.get(key, "days", left.days(),
                "hours", left.hours(), "minutes", left.minutes()));
    }

    private void load(UUID player) {
        tasks.run(player, c -> storage.expiresAt(c, player), expires -> remember(player, expires.orElse(0)),
                () -> plugin.getLogger().warning("프리미엄 상태를 읽지 못했습니다: " + player));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        expiry.remove(event.getPlayer().getUniqueId());
    }
}
