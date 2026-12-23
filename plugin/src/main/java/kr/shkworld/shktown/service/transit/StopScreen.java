package kr.shkworld.shktown.service.transit;

import de.flyingfinger.glyphwork.api.Glyphwork;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * 열려 있는 버스 정류장 화면(Glyphwork 메뉴)을 다시 그리거나 닫는다. 기다리는 동안 휴대폰처럼 다른 화면을 열었으면 건드리지 않는다.
 * Glyphwork가 켜져 있을 때만 {@link #glyphwork}를 부른다.
 */
public interface StopScreen {
    /** 화면을 쓰지 않는다. */
    StopScreen NONE = new StopScreen() {
        @Override
        public void redraw(Player player) {
        }

        @Override
        public void close(Player player) {
        }
    };

    void redraw(Player player);

    void close(Player player);

    /** @param menu 정류장 메뉴의 기본 이름. 글꼴에 따라 뒤에 이름이 더 붙는다 */
    static StopScreen glyphwork(Supplier<String> menu) {
        return new StopScreen() {
            @Override
            public void redraw(Player player) {
                if (open(player)) {
                    Glyphwork.get().redraw(player);
                }
            }

            @Override
            public void close(Player player) {
                if (open(player)) {
                    Glyphwork.get().close(player);
                }
            }

            private boolean open(Player player) {
                var scene = Glyphwork.get().openScene(player);
                var id = "menu:" + menu.get();
                return scene != null && !menu.get().isEmpty() && (scene.id().equals(id) || scene.id().startsWith(id + "-"));
            }
        };
    }
}
