package kr.shkworld.shktown.integration.glyphwork;

import de.flyingfinger.glyphwork.api.Glyphwork;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Optional;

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
        public boolean fits(Player player, String notice) {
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

    /** 지금 보이는 화면에 안내 칸이 있고 이 안내가 그 안에서 잘리지 않는다. 화면을 가린 상자 창이 열려 있으면 false다. */
    boolean fits(Player player, String notice);

    /** 열린 화면이 있으면 지금 값으로 다시 그린다. */
    void redraw(Player player);

    /** 열린 화면이 있으면 닫는다. */
    void close(Player player);

    /** SHKTown이 켜진 뒤에 Glyphwork가 켜지거나 꺼질 수 있어 부를 때마다 확인한다. */
    static OpenScreen of(JavaPlugin plugin) {
        var areas = new NoticeAreas(plugin.getDataFolder().toPath().resolveSibling("Glyphwork").resolve("menus"));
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
            public boolean fits(Player player, String notice) {
                return open(player) && player.getOpenInventory().getTopInventory().getType() == InventoryType.CRAFTING
                        && Screens.menu(player).map(areas::of).filter(area -> area.fits(notice)).isPresent();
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

        /** 메뉴 파일 이름. 메뉴 파일로 연 화면이 아니면 비어 있다. */
        private static Optional<String> menu(Player player) {
            var id = Glyphwork.get().openScene(player).id();
            return id.startsWith("menu:") ? Optional.of(id.substring("menu:".length())) : Optional.empty();
        }

        private static void redraw(Player player) {
            Glyphwork.get().redraw(player);
        }

        private static void close(Player player) {
            Glyphwork.get().close(player);
        }
    }
}
