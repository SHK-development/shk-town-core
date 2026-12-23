package kr.shkworld.shktown.listener.item;

import java.util.Map;
import java.util.WeakHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * 블록을 보며 한 번 우클릭하면 서버는 사용 신호를 두 번 받는다. 마지막 1개를 열어 손의 아이템이 바뀌면 두 번째 신호가 방금 나온
 * 물건을 또 쓰므로, 연 직후의 신호는 받지 않는다.
 */
public final class OpenGuard {
    /** 우클릭을 누르고 있을 때 다음 사용까지의 간격(4틱)보다 짧아야 한다. */
    private static final int TICKS = 3;

    private final Map<Player, Integer> opened = new WeakHashMap<>();

    public void opened(Player player) {
        opened.put(player, Bukkit.getCurrentTick());
    }

    public boolean justOpened(Player player) {
        var tick = opened.get(player);
        return tick != null && Bukkit.getCurrentTick() - tick < TICKS;
    }
}
