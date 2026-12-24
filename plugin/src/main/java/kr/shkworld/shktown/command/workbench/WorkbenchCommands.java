package kr.shkworld.shktown.command.workbench;

import kr.shkworld.shktown.core.workbench.RecipeFilter;
import kr.shkworld.shktown.core.workbench.StopReason;
import kr.shkworld.shktown.listener.workbench.WorkbenchScreens;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.workbench.WorkbenchEngine;
import kr.shkworld.shktown.service.workbench.WorkbenchView;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 작업대 제어 (UI 연동 규약). 외부 화면(Glyphwork 버튼, NPC)은 이 명령으로 엔진을 조작하고 상태는 placeholder로 읽는다.
 * <ul>
 *   <li>플레이어 {@code /작업대 [상태|레시피 <ID> [모두]|즐겨찾기 <ID> [위치]|시작|중단|닫기]}: 열린 작업대 조작.
 *       {@code 모두}는 조리대의 레시피 목록에서 만들 수 있는 만큼 올린다</li>
 *   <li>플레이어 {@code /작업대 필터 <all|favorite|craftable>}, {@code /작업대 쪽 <다음|이전>}, {@code /작업대 보호}: Glyphwork 화면의 단추</li>
 *   <li>운영진·콘솔 {@code /shkworkbench open <플레이어> <작업대> [menu|glyphwork|none]}: 작업대 열기 (연 자리 기준). 화면을
 *       적지 않으면 설정대로, menu는 상자 화면, none은 화면 없이</li>
 *   <li>{@code /shkworkbench close <플레이어>}, {@code /shkworkbench here <작업대>}: 바라보는 블록의 설정 줄 출력</li>
 * </ul>
 */
public final class WorkbenchCommands implements CommandExecutor {
    private static final Map<String, RecipeFilter> FILTERS = Map.of("all", RecipeFilter.ALL, "favorite", RecipeFilter.FAVORITES,
            "craftable", RecipeFilter.CRAFTABLE);
    private static final Map<String, Integer> PAGES = Map.of("다음", 1, "이전", -1);

    private final JavaPlugin plugin;
    private final WorkbenchEngine engine;
    private final WorkbenchScreens screens;
    private final Messages messages;

    public WorkbenchCommands(JavaPlugin plugin, WorkbenchEngine engine, WorkbenchScreens screens, Messages messages) {
        this.plugin = plugin;
        this.engine = engine;
        this.screens = screens;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("작업대"), "plugin.yml에 없는 명령: 작업대").setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("shkworkbench"), "plugin.yml에 없는 명령: shkworkbench").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return command.getName().equals("shkworkbench") ? admin(sender, args) : player(sender, args);
    }

    private boolean player(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        String sub = args.length == 0 ? "상태" : args[0];
        switch (sub) {
            case "상태" -> {
                var s = engine.status(player.getUniqueId());
                if (s.state().equals("closed")) {
                    messages.send(player, "workbench.not-open");
                } else {
                    messages.send(player, "workbench.status", "station", s.stationName(), "recipe",
                            s.recipeName().isEmpty() ? "-" : s.recipeName(), "state", messages.get("workbench.state." + s.state(), "action",
                                    engine.session(player.getUniqueId()).map(open -> open.action(messages)).orElse(Component.empty())),
                            "produced", s.produced(), "failed", s.failed());
                }
            }
            case "레시피" -> {
                boolean all = args.length == 3 && args[2].equals("모두");
                if (args.length != 2 && !all) {
                    messages.send(player, "workbench.usage");
                } else if (!screens.scene().pick(player, args[1], all)) {
                    engine.select(player, args[1]);
                }
            }
            case "즐겨찾기" -> {
                Integer position = args.length == 3 ? position(args[2]) : null;
                if (args.length == 2) {
                    engine.toggleFavorite(player, args[1]);
                } else if (position != null) {
                    engine.moveFavorite(player, args[1], position);
                } else {
                    messages.send(player, "workbench.usage");
                }
            }
            case "필터" -> {
                var filter = args.length == 2 ? FILTERS.get(args[1].toLowerCase(Locale.ROOT)) : null;
                if (filter == null) {
                    messages.send(player, "workbench.usage");
                } else if (!screens.scene().filter(player, filter)) {
                    messages.send(player, "workbench.not-open");
                }
            }
            case "쪽" -> {
                var by = args.length == 2 ? PAGES.get(args[1]) : null;
                if (by == null) {
                    messages.send(player, "workbench.usage");
                } else if (!screens.scene().turn(player, by)) {
                    messages.send(player, "workbench.not-open");
                }
            }
            case "보호" -> engine.toggleProtection(player);
            case "시작" -> engine.start(player);
            case "중단" -> engine.stop(player);
            case "닫기" -> {
                if (!screens.scene().back(player)) {
                    engine.close(player.getUniqueId(), StopReason.CLOSED, true);
                }
            }
            default -> messages.send(player, "workbench.usage");
        }
        return true;
    }

    /** 1부터 쓰는 위치 입력을 0부터인 값으로. 숫자가 아니거나 1보다 작으면 null. */
    private static Integer position(String text) {
        try {
            int value = Integer.parseInt(text);
            return value < 1 ? null : value - 1;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shktown.workbench.admin")) {
            sender.sendMessage("권한이 없습니다.");
            return true;
        }
        if (args.length >= 3 && args[0].equalsIgnoreCase("open")) {
            var target = plugin.getServer().getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage("접속 중인 플레이어가 아닙니다: " + args[1]);
                return true;
            }
            var view = switch (args.length == 4 ? args[3].toLowerCase(Locale.ROOT) : "") {
                case "menu" -> screens.menu();
                case "glyphwork" -> screens.sceneOrMenu();
                case "none" -> WorkbenchView.NONE;
                default -> screens.of(args[2]);
            };
            engine.open(target, args[2], target.getLocation(), view);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("close")) {
            var target = plugin.getServer().getPlayerExact(args[1]);
            if (target != null) {
                engine.close(target.getUniqueId(), StopReason.CLOSED, true);
            }
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("here")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("플레이어만 사용할 수 있습니다.");
                return true;
            }
            var block = player.getTargetBlockExact(6);
            if (block == null) {
                sender.sendMessage("6블록 안의 블록을 바라봐 주세요.");
                return true;
            }
            if (engine.config().station(args[1]).isEmpty()) {
                sender.sendMessage("workbench.yml에 없는 작업대입니다: " + args[1]);
                return true;
            }
            String line = "\"" + block.getWorld().getName() + "," + block.getX() + "," + block.getY() + "," + block.getZ() + "\"";
            sender.sendMessage("workbench.yml stations." + args[1] + ".blocks 에 추가: - " + line);
            plugin.getLogger().info("작업대 위치 조각 (" + args[1] + "): - " + line);
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            engine.config().stations().forEach((id, placed) -> sender.sendMessage(id + " (" + placed.station().name()
                    + ", " + placed.station().profession() + ", 위치 " + placed.blocks().size() + "곳)"));
            return true;
        }
        return false;
    }
}
