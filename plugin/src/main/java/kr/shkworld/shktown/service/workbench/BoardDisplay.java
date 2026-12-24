package kr.shkworld.shktown.service.workbench;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 도마·믹싱볼 위에 띄우는 진행 안내 글자 (COOK-REQ-010, [임시: UI/UX 시안 대기])와 올린 재료의 실물. 글자는 조리대를 쓰는
 * 플레이어에게만, 실물은 모두에게 보인다 (조리대 한 대는 한 명만 쓴다).
 *
 * <p>월드에 남지 않게 한다: 엔티티를 저장하지 않으므로({@code setPersistent(false)}) 서버 종료·청크 언로드에 남지 않는다.
 * 세션이 끝나거나 안내할 투입물이 없어지면 {@link #clear}로 지우고, 플러그인을 끌 때 {@link #clearAll}로 모두 지운다.
 * 메인 스레드에서만 쓴다.
 */
final class BoardDisplay {
    /** 재료 실물 하나의 크기와, 여러 개를 둥글게 벌려 놓는 반지름 (블록). */
    private static final float ITEM_SIZE = 0.4f;
    private static final double ITEM_SPREAD = 0.2;

    private record Shown(TextDisplay entity, Component text, WorkbenchSession session, List<ItemStack> items,
                         List<ItemDisplay> models) {
        void remove() {
            entity.remove();
            models.forEach(ItemDisplay::remove);
        }
    }

    private final JavaPlugin plugin;
    private double height;
    private double itemHeight;
    private final Map<UUID, Shown> shown = new HashMap<>();

    BoardDisplay(JavaPlugin plugin, double height, double itemHeight) {
        this.plugin = plugin;
        heights(height, itemHeight);
    }

    /** 다음에 띄우는 것부터 이 높이를 쓴다. */
    void heights(double text, double item) {
        height = text;
        itemHeight = item;
    }

    /**
     * 이 플레이어의 글자와 재료 실물을 보인다. 없으면 만들고, 내용이 같으면 아무것도 하지 않는다.
     *
     * @param items 올린 재료 (종류마다 1개짜리 묶음)
     */
    void show(Player player, WorkbenchSession session, Component text, List<ItemStack> items) {
        var current = shown.get(player.getUniqueId());
        if (current != null && current.session() == session && current.entity().isValid()) {
            boolean sameItems = current.items().equals(items) && current.models().stream().allMatch(ItemDisplay::isValid);
            if (!current.text().equals(text)) {
                current.entity().text(text);
            }
            if (!sameItems) {
                current.models().forEach(ItemDisplay::remove);
            }
            if (!sameItems || !current.text().equals(text)) {
                shown.put(player.getUniqueId(), new Shown(current.entity(), text, session, items,
                        sameItems ? current.models() : models(session, items)));
            }
            return;
        }
        clear(player.getUniqueId());
        var at = session.anchor().clone().add(0, height, 0);
        var entity = at.getWorld().spawn(at, TextDisplay.class, display -> {
            display.setPersistent(false);
            display.setVisibleByDefault(false);
            display.setBillboard(Display.Billboard.CENTER);
            display.setViewRange(0.2f);
            display.text(text);
        });
        player.showEntity(plugin, entity);
        shown.put(player.getUniqueId(), new Shown(entity, text, session, items, models(session, items)));
    }

    /** 재료를 조리대 위에 눕혀 놓는다. 여러 종류면 둥글게 벌린다. */
    private List<ItemDisplay> models(WorkbenchSession session, List<ItemStack> items) {
        var center = session.anchor().clone().add(0, itemHeight, 0);
        center.setYaw(0);
        center.setPitch(0);
        var models = new ArrayList<ItemDisplay>();
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            double angle = 2 * Math.PI * i / items.size();
            double spread = items.size() == 1 ? 0 : ITEM_SPREAD;
            // 겹친 그림이 깜박이지 않게 하나마다 조금씩 띄운다
            var at = center.clone().add(Math.cos(angle) * spread, i * 0.005, Math.sin(angle) * spread);
            models.add(at.getWorld().spawn(at, ItemDisplay.class, display -> {
                display.setPersistent(false);
                display.setItemStack(item);
                display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                display.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f((float) (Math.PI / 2), 1, 0, 0),
                        new Vector3f(ITEM_SIZE), new AxisAngle4f()));
            }));
        }
        return List.copyOf(models);
    }

    void clear(UUID playerId) {
        var current = shown.remove(playerId);
        if (current != null) {
            current.remove();
        }
    }

    void clearAll() {
        shown.values().forEach(Shown::remove);
        shown.clear();
    }

    /** 글자를 띄우고 있는 플레이어 수 (테스트·진단용). */
    int size() {
        return shown.size();
    }
}
