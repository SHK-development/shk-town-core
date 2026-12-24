package kr.shkworld.shktown.integration.glyphwork;

import de.flyingfinger.glyphwork.api.Glyphwork;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 플레이어가 보고 있는 Glyphwork 화면(폰, 상점, 설정). 화면은 누를 때만 다시 그려지므로 뒤늦게 온 값은 {@link #redraw}로 보여 준다.
 * 메인 스레드에서만 부른다.
 */
public interface OpenScreen {
    /** Glyphwork가 없다. */
    OpenScreen NONE = new OpenScreen() {
        @Override
        public boolean open(Player player) {
            return false;
        }

        @Override
        public boolean showing(Player player, String menu) {
            return false;
        }

        @Override
        public void redraw(Player player) {
        }

        @Override
        public void close(Player player) {
        }
    };

    boolean open(Player player);

    /** 지금 열린 화면이 이 메뉴다. 글꼴에 따라 이름 뒤에 {@code -이름}이 붙은 메뉴도 같은 메뉴로 본다. */
    boolean showing(Player player, String menu);

    /** 열린 화면이 있으면 지금 값으로 바로 다시 그린다. 상자 창이 화면을 가리고 있으면 그리지 않는다. */
    void redraw(Player player);

    /** 열린 화면이 있으면 닫는다. */
    void close(Player player);

    /** SHKTown이 켜진 뒤에 Glyphwork가 켜지거나 꺼질 수 있어 부를 때마다 확인한다. */
    static OpenScreen of(JavaPlugin plugin) {
        return new OpenScreen() {
            @Override
            public boolean open(Player player) {
                return plugin.getServer().getPluginManager().isPluginEnabled("Glyphwork") && Screens.open(player);
            }

            @Override
            public boolean showing(Player player, String menu) {
                return plugin.getServer().getPluginManager().isPluginEnabled("Glyphwork") && Screens.showing(player, menu);
            }

            @Override
            public void redraw(Player player) {
                if (open(player)) {
                    Screens.redraw(player);
                }
            }

            @Override
            public void close(Player player) {
                if (open(player)) {
                    Screens.close(player);
                }
            }
        };
    }

    /** Glyphwork 클래스를 쓰는 곳. Glyphwork가 켜져 있을 때만 불린다. */
    final class Screens {
        private Screens() {
        }

        private static boolean open(Player player) {
            return Glyphwork.get().openScene(player) != null;
        }

        private static boolean showing(Player player, String menu) {
            var scene = Glyphwork.get().openScene(player);
            var id = "menu:" + menu;
            return scene != null && (scene.id().equals(id) || scene.id().startsWith(id + "-"));
        }

        private static void redraw(Player player) {
            Glyphwork.get().redraw(player);
        }

        private static void close(Player player) {
            Glyphwork.get().close(player);
        }
    }
}
