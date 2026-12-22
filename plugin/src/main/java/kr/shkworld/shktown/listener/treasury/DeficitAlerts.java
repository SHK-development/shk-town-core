package kr.shkworld.shktown.listener.treasury;

import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Account;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 국고·기관 공금 적자 알림 (경찰·시청·의료대원 기획서). 적자는 제한 없이 허용하고, 잔액이 기준 이하로 처음 내려갈 때
 * 알림 권한({@code shktown.treasury.alert}: 대통령·관리자) 보유자에게 알린다. 적자가 이어지는 동안은 반복하지 않고,
 * 기준 위로 회복한 뒤 다시 내려가면 알린다. 접속해 있지 않았던 대상은 접속할 때 기준 이하 계정을 본다.
 */
public final class DeficitAlerts implements Listener {
    public static final String PERMISSION = "shktown.treasury.alert";

    private final JavaPlugin plugin;
    private final TreasuryStorage storage;
    private final PlayerTasks tasks;
    private final Messages messages;
    private volatile long threshold;

    public DeficitAlerts(JavaPlugin plugin, TreasuryStorage storage, PlayerTasks tasks, Messages messages,
                         long threshold) {
        this.plugin = plugin;
        this.storage = storage;
        this.tasks = tasks;
        this.messages = messages;
        this.threshold = threshold;
    }

    /** 다시 읽기(/shktown reload config). */
    public void reload(long threshold) {
        this.threshold = threshold;
    }

    /** 커밋된 변경 뒤에 메인 스레드에서 부른다. {@code delta}는 그 계정에 반영된 증감이다. */
    public void changed(String account, long balanceAfter, long delta) {
        if (!TreasuryTypes.crossedBelow(balanceAfter - delta, balanceAfter, threshold)) {
            return;
        }
        plugin.getLogger().warning("[국고] 적자 기준 도달: account=" + account + ", balance=" + balanceAfter);
        for (var player : plugin.getServer().getOnlinePlayers()) {
            if (player.hasPermission(PERMISSION)) {
                messages.send(player, "treasury.deficit", "account", account, "balance", balanceAfter);
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        if (!player.hasPermission(PERMISSION)) {
            return;
        }
        tasks.run(player.getUniqueId(),
                connection -> storage.list(connection).stream().filter(a -> a.balance() <= threshold).toList(),
                accounts -> {
                    for (Account account : accounts) {
                        messages.send(player, "treasury.deficit", "account", account.name(),
                                "balance", account.balance());
                    }
                },
                () -> plugin.getLogger().warning("[국고] 접속 시 적자 계정을 확인하지 못했습니다."));
    }
}
