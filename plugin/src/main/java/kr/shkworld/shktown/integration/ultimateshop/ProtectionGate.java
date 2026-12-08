package kr.shkworld.shktown.integration.ultimateshop;

import kr.shkworld.shktown.core.market.MarketPermissions;
import kr.shkworld.shktown.core.market.MarketProtection;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.function.BooleanSupplier;

/**
 * 상점 보호의 운영 시작 조건 (market.md MARKET-DEC-007). UltimateShop 클래스를 참조하지 않으므로 보호를 켜지
 * 못한 경우에도 동작한다.
 * <ul>
 *   <li>보호 FAILED: 일반 플레이어는 접속 즉시 내보내고, 이미 접속한 일반 플레이어도 내보낸다.
 *       {@link #BYPASS}는 점검용 접속만 허용한다(상점 거래는 여전히 모두 취소됨).</li>
 *   <li>1초마다 상태 점검: UltimateShop 재로드·새 설치, 보호 리스너 해제를 감지하면 FAILED로 바꾼다(재시작 전까지 유지).</li>
 * </ul>
 */
public final class ProtectionGate implements Listener {
    public static final String BYPASS = MarketPermissions.BYPASS;

    private final JavaPlugin plugin;
    private final MarketProtection protection;
    private final Plugin activatedShop;
    private final BooleanSupplier listenersRegistered;

    /** @param activatedShop 보호를 연결한 UltimateShop 인스턴스, 없으면 null */
    public ProtectionGate(JavaPlugin plugin, MarketProtection protection, Plugin activatedShop,
                          BooleanSupplier listenersRegistered) {
        this.plugin = plugin;
        this.protection = protection;
        this.activatedShop = activatedShop;
        this.listenersRegistered = listenersRegistered;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::check, 20L, 20L);
        if (protection.status() == MarketProtection.Status.FAILED) {
            plugin.getLogger().severe("상점 보호 기능을 켜지 못했습니다: " + protection.failure()
                    + ". 일반 플레이어 접속을 거부합니다 (" + BYPASS + "만 점검용 접속). 원인을 해결하고 서버를 재시작하세요.");
            enforce();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (!protection.admits(player.hasPermission(BYPASS))) {
            kick(player);
        } else if (protection.status() == MarketProtection.Status.FAILED) {
            player.sendMessage("[SHK] 점검 접속: 상점 보호 기능 비정상 (" + protection.failure() + "). 상점 거래는 모두 막혀 있습니다.");
        }
    }

    void check() {
        if (protection.status() == MarketProtection.Status.FAILED) {
            enforce();
            return;
        }
        var current = plugin.getServer().getPluginManager().getPlugin("UltimateShop");
        boolean listening = protection.status() != MarketProtection.Status.ACTIVE || listenersRegistered.getAsBoolean();
        var problem = MarketProtection.runtimeProblem(current != null, current == activatedShop, listening);
        if (problem.isPresent() && protection.fail(problem.get())) {
            plugin.getLogger().severe("운영 중 상점 보호 기능이 꺼졌습니다: " + problem.get()
                    + ". 일반 플레이어를 내보내고 접속을 거부합니다. 서버를 재시작해야 정상화됩니다.");
            enforce();
        }
    }

    private void enforce() {
        for (var player : plugin.getServer().getOnlinePlayers()) {
            if (!protection.admits(player.hasPermission(BYPASS))) {
                kick(player);
            }
        }
    }

    private void kick(Player player) {
        player.kick(Component.text("서버 점검 중입니다 (상점 보호 기능 확인 필요). 잠시 후 다시 접속해 주세요."));
    }
}
