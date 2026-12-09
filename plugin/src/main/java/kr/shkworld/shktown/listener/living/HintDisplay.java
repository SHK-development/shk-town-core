package kr.shkworld.shktown.listener.living;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Color;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 시선 힌트·진행 이미지 표시 (채광·벌목·농사 공통). 플레이어마다 {@code ItemDisplay} 하나를 그 플레이어에게만 보여 주고,
 * 모델(리소스팩 {@code littleroom_resourcenodepack:node_tip_*}·{@code node_progress_*})이 바뀔 때만 다시 만든다.
 * 메인 스레드 전용. 엔티티는 저장하지 않으므로 서버 종료 때 남지 않는다.
 */
public final class HintDisplay {
    private record Shown(ItemDisplay display, String model) {}

    private final JavaPlugin plugin;
    private final Map<UUID, Shown> shown = new HashMap<>();
    private record Caption(TextDisplay display, Component text) {}

    /** 이미지 아래에 붙는 한 줄 문구 (남은 횟수·남은 시간). 이미지 중심보다 이만큼 아래에 둔다. */
    public static final double CAPTION_DROP = 0.42;
    private final Map<UUID, Caption> captions = new HashMap<>();

    /**
     * 문구 모양. scale은 글자 크기 배율, drop은 이미지 중심에서 문구까지 내리는 거리(블록)다.
     * plain이면 반투명 검은 배경을 없애고 그림자만 둬 이미지와 한 덩어리처럼 보이게 한다.
     */
    public record Style(double scale, double drop, boolean plain) {
        public static final Style DEFAULT = new Style(1.0, CAPTION_DROP, false);
    }

    public HintDisplay(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void show(Player player, Location at, String model) {
        var current = shown.get(player.getUniqueId());
        if (current != null && current.display().isValid() && current.model().equals(model)
                && current.display().getWorld().equals(at.getWorld())) {
            if (current.display().getLocation().distanceSquared(at) > 1.0E-4) {
                current.display().teleport(at);
            }
            return;
        }
        clear(player);
        var display = at.getWorld().spawn(at, ItemDisplay.class, entity -> {
            entity.setBillboard(Display.Billboard.CENTER);
            entity.setPersistent(false);
            entity.setVisibleByDefault(false);
            entity.setItemStack(icon(model));
        });
        player.showEntity(plugin, display);
        shown.put(player.getUniqueId(), new Shown(display, model));
    }

    public void clear(Player player) {
        clear(player.getUniqueId());
    }

    /**
     * 플레이어에게만 보이는 한 줄 문구를 {@code imageAt}(이미지 위치) 바로 아래에 둔다. 문구가 같으면 다시 만들지 않는다.
     */
    public void caption(Player player, Location imageAt, Component text) {
        caption(player, imageAt, text, Style.DEFAULT);
    }

    public void caption(Player player, Location imageAt, Component text, Style style) {
        var at = imageAt.clone().add(0, -style.drop(), 0);
        var current = captions.get(player.getUniqueId());
        if (current != null && current.display().isValid() && current.display().getWorld().equals(at.getWorld())) {
            if (current.display().getLocation().distanceSquared(at) > 1.0E-4) {
                current.display().teleport(at);
            }
            if (!current.text().equals(text)) {
                current.display().text(text);
                captions.put(player.getUniqueId(), new Caption(current.display(), text));
            }
            return;
        }
        clearCaption(player.getUniqueId());
        var display = at.getWorld().spawn(at, TextDisplay.class, entity -> {
            entity.setBillboard(Display.Billboard.CENTER);
            entity.setPersistent(false);
            entity.setVisibleByDefault(false);
            entity.text(text);
            if (style.scale() != 1.0) {
                float scale = (float) style.scale();
                entity.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(scale, scale, scale),
                        new AxisAngle4f()));
            }
            if (style.plain()) {
                entity.setDefaultBackground(false);
                entity.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
                entity.setShadowed(true);
            }
        });
        player.showEntity(plugin, display);
        captions.put(player.getUniqueId(), new Caption(display, text));
    }

    public void clearCaption(UUID id) {
        var current = captions.remove(id);
        if (current != null) {
            current.display().remove();
        }
    }

    public void clear(UUID id) {
        clearCaption(id);
        var current = shown.remove(id);
        if (current != null) {
            current.display().remove();
        }
    }

    public void clearAll() {
        shown.values().forEach(current -> current.display().remove());
        shown.clear();
        captions.values().forEach(current -> current.display().remove());
        captions.clear();
    }

    static ItemStack icon(String model) {
        var icon = new ItemStack(Material.INK_SAC);
        icon.editMeta(meta -> meta.setItemModel(Objects.requireNonNull(NamespacedKey.fromString(model), model)));
        return icon;
    }
}
