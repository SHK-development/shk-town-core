package kr.shkworld.shktown.listener.living;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.living.FarmingStorage.Owner;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 밭 가운데 물 위에 띄우는 주인 이름. 주인이 없으면 구매할 수 있다고 알린다.
 * 엔티티는 저장하지 않으므로 청크가 내려가거나 서버가 꺼지면 사라지고, {@link #update}가 다시 만든다. 메인 스레드 전용.
 */
final class PlotSigns {
    /** 밭 바닥에서 글자까지의 높이. 다 자란 작물보다 위에 둔다. */
    private static final double HEIGHT = 2.2;
    /** 글자가 보이는 거리 배율 (1이면 약 64블록). */
    private static final float VIEW_RANGE = 0.35f;

    private record Sign(TextDisplay display, FarmingRules.Plot plot, Component text) {}

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Map<String, Sign> signs = new HashMap<>();
    /** 접속하지 않은 주인의 이름은 파일에서 찾으므로 한 번만 찾는다. */
    private final Map<UUID, String> names = new HashMap<>();

    PlotSigns(JavaPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    /** 불러온 청크의 밭 글자를 지금 주인에 맞춘다. 바뀐 것이 없으면 아무것도 하지 않는다. */
    void update(List<FarmingRules.Plot> plots, Map<String, Owner> owners) {
        signs.entrySet().removeIf(entry -> {
            boolean stale = !plots.contains(entry.getValue().plot());
            if (stale) {
                entry.getValue().display().remove();
            }
            return stale;
        });
        for (var plot : plots) {
            var world = plugin.getServer().getWorld(plot.world());
            var at = new Location(world, plot.x() + FarmingRules.PLOT_SIZE / 2.0, plot.y() + HEIGHT,
                    plot.z() + FarmingRules.PLOT_SIZE / 2.0);
            if (world == null || !world.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) {
                continue;
            }
            var text = text(owners.get(plot.id()));
            var sign = signs.get(plot.id());
            if (sign != null && sign.display().isValid()) {
                if (!sign.text().equals(text)) {
                    sign.display().text(text);
                    signs.put(plot.id(), new Sign(sign.display(), plot, text));
                }
                continue;
            }
            var display = world.spawn(at, TextDisplay.class, entity -> {
                entity.setPersistent(false);
                entity.setBillboard(Display.Billboard.CENTER);
                entity.setViewRange(VIEW_RANGE);
                entity.text(text);
            });
            signs.put(plot.id(), new Sign(display, plot, text));
        }
    }

    private Component text(Owner owner) {
        if (owner == null) {
            return messages.get("living.farming.sign-free");
        }
        var online = plugin.getServer().getPlayer(owner.player());
        if (online != null) {
            names.put(owner.player(), online.getName());
        }
        var name = names.computeIfAbsent(owner.player(), id -> {
            var known = plugin.getServer().getOfflinePlayer(id).getName();
            return known == null ? "" : known;
        });
        return name.isEmpty() ? messages.get("living.farming.sign-owned") : messages.get("living.farming.sign-owner", "owner", name);
    }
}
