package kr.shkworld.shktown.service.workbench;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 도마·믹싱볼 위에 띄우는 진행 안내 글자 (COOK-REQ-010, [임시: UI/UX 시안 대기]). 투입 재료 목록과 클릭 횟수를 보여 준다.
 * 조리대를 쓰는 플레이어마다 하나이고 그 플레이어에게만 보인다 (한 조리대를 여럿이 쓸 때 글자가 겹치지 않게).
 *
 * <p>월드에 남지 않게 한다: 엔티티를 저장하지 않으므로({@code setPersistent(false)}) 서버 종료·청크 언로드에 남지 않는다.
 * 세션이 끝나거나 안내할 투입물이 없어지면 {@link #clear}로 지우고, 플러그인을 끌 때 {@link #clearAll}로 모두 지운다.
 * 메인 스레드에서만 쓴다.
 */
final class BoardDisplay {
    private record Shown(TextDisplay entity, Component text, WorkbenchSession session) {}

    private final JavaPlugin plugin;
    private double height;
    private final Map<UUID, Shown> shown = new HashMap<>();

    BoardDisplay(JavaPlugin plugin, double height) {
        this.plugin = plugin;
        this.height = height;
    }

    /** 다음에 띄우는 글자부터 이 높이를 쓴다. */
    void height(double next) {
        height = next;
    }

    /** 이 플레이어의 글자를 {@code text}로 보인다. 없으면 만들고, 내용이 같으면 아무것도 하지 않는다. */
    void show(Player player, WorkbenchSession session, Component text) {
        var current = shown.get(player.getUniqueId());
        if (current != null && current.session() == session && current.entity().isValid()) {
            if (!current.text().equals(text)) {
                current.entity().text(text);
                shown.put(player.getUniqueId(), new Shown(current.entity(), text, session));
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
        shown.put(player.getUniqueId(), new Shown(entity, text, session));
    }

    void clear(UUID playerId) {
        var current = shown.remove(playerId);
        if (current != null) {
            current.entity().remove();
        }
    }

    void clearAll() {
        shown.values().forEach(s -> s.entity().remove());
        shown.clear();
    }

    /** 글자를 띄우고 있는 플레이어 수 (테스트·진단용). */
    int size() {
        return shown.size();
    }
}
