package kr.shkworld.shktown.listener.premium;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.listener.storage.PersonalVault;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.service.premium.PremiumStatus;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 프리미엄 전용 엔더창고 27칸 (premium.md PREMIUM-REQ-002~005·007). 저장 규칙은 {@link PersonalVault}.
 *
 * <p>열 때마다 DB에서 만료 시각을 다시 읽고, 1분마다 열린 창고의 주인이 만료됐으면 닫는다. 만료돼도 내용은 지우지 않는다
 * (PREMIUM-OPEN-001 결정 전).
 */
public final class PremiumEnder extends PersonalVault {
    public static final int SIZE = 27;
    private static final long EXPIRY_CHECK_TICKS = 20L * 60;

    private final PremiumStorage storage;
    private final PremiumStatus status;

    /** @param blocked 넣을 수 없는 아이템 ID ([의료] 아이템, PREMIUM-REQ-005, 임시 설정 PREMIUM-OPEN-003) */
    public PremiumEnder(JavaPlugin plugin, DataSource database, PremiumStorage storage, PremiumStatus status,
                        PlayerTasks tasks, ServiceGate gate, Messages messages, Set<String> blocked) {
        super(plugin, database, tasks, gate, messages, blocked);
        this.storage = storage;
        this.status = status;
    }

    @Override
    public void enable() {
        super.enable();
        plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> closeIf(id -> !status.isPremium(id), player -> player.sendMessage(messages.get("premium.ender.expired"))),
                EXPIRY_CHECK_TICKS, EXPIRY_CHECK_TICKS);
    }

    @Override
    protected Access read(Connection c, UUID player, boolean needBox) throws SQLException {
        long expires = storage.expiresAt(c, player).orElse(0);
        var box = needBox ? storage.ender(c, player).map(ender -> new Box(ender.contents(), ender.revision()))
                : Optional.<Box>empty();
        // 메인 스레드로 돌아가 기억한다 (PremiumStatus 캐시는 메인 스레드 전용이 아니어도 판정은 열기 직전 값으로 한다).
        long now = status.now();
        plugin.getServer().getScheduler().runTask(plugin, () -> status.remember(player, expires));
        return new Access(expires > now, SIZE, box);
    }

    @Override
    protected boolean save(Connection c, UUID player, byte[] contents, long revision) throws SQLException {
        return storage.saveEnder(c, player, contents, revision);
    }

    @Override
    protected Component title() {
        return messages.get("premium.ender.title");
    }

    @Override
    protected void denied(Player player) {
        player.sendMessage(messages.get("premium.ender.not-premium"));
    }

    @Override
    protected void unavailable(Player player) {
        player.sendMessage(messages.get("premium.ender.unavailable"));
    }

    @Override
    protected void blockedNotice(Player player) {
        player.sendActionBar(messages.get("premium.ender.blocked-item"));
    }

    @Override
    protected String label() {
        return "엔더창고";
    }
}
