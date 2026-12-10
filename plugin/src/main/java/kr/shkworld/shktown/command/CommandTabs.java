package kr.shkworld.shktown.command;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * 모든 명령의 탭 완성을 한곳에서 등록한다. 실행기(Executor) 등록과 독립이므로 기능이 꺼져 있어도 안전하다.
 * 새 명령을 추가하면 {@link #register}의 목록에 한 줄을 더한다. 인자 위치별 후보는 {@link #at}로 선언한다.
 */
public final class CommandTabs {
    private static final String PLAYER = "@player";
    private static final List<String> SITES = java.util.Arrays.stream(kr.shkworld.shktown.core.storage.StorageSite.values())
            .map(kr.shkworld.shktown.core.storage.StorageSite::id).toList();

    private CommandTabs() {}

    public static void register(JavaPlugin plugin) {
        Map<String, TabCompleter> tabs = Map.ofEntries(
                Map.entry("벌목", at(List.of("도끼구매"))),
                Map.entry("채광", at(List.of("곡괭이구매"))),
                Map.entry("낚시", at(List.of("낚싯대구매"))),
                Map.entry("농사", at(List.of("낫구매", "라이센스구매"))),
                Map.entry("도축", at(List.of("칼구매", "라이센스구매"))),
                Map.entry("벌목교환", at(List.of("나무열매", "묘목", "버섯"))),
                Map.entry("채광교환", at(List.of("유황", "자수정"))),
                Map.entry("벌목납품", at(List.of("E", "D", "C"))),
                Map.entry("채광납품", at(List.of("석탄", "구리", "철"))),
                Map.entry("낚시납품", at(List.of("농어", "잉어", "연어"))),
                Map.entry("농사보호", at(List.of("켜기", "끄기"))),
                Map.entry("농지", at(List.of("서류구매"), List.of("1", "2"))),
                Map.entry("농지관리", at(List.of("정보", "회수"), List.of("<농지ID>"), List.of("<사유>"))),
                Map.entry("도축장", sub(Map.of(
                        "정보", List.of(),
                        "나가기", List.of(),
                        "입장권구매", List.of(List.of("기본", "추가"), List.of("1", "5", "10")),
                        "입장", List.of(List.of("닭", "돼지", "소"))))),
                Map.entry("도축장관리", sub(Map.of(
                        "도전권지급", List.of(List.of(PLAYER), List.of("1", "5")),
                        "입장초기화", List.of(List.of(PLAYER))))),
                Map.entry("shklicense", sub(Map.of("give", List.of(List.of(PLAYER),
                        List.of("woodcutting", "mining", "fishing", "farming", "gathering", "skinning"))))),
                Map.entry("shktx", sub(Map.of(
                        "pending", List.of(),
                        "inspect", List.of(List.of("<거래ID>")),
                        "cancel", List.of(List.of("<거래ID>"), List.of("compensated", "<사유>")),
                        "promote", List.of(List.of("<거래ID>"), List.of("materials_settled"), List.of("<사유>"))))),
                Map.entry("shktreasury", sub(Map.of(
                        "status", List.of(),
                        "log", List.of(List.of("treasury", "<계정>"), List.of("10", "50")),
                        "open", List.of(List.of("<계정ID>"), List.of("<이름>")),
                        "deposit", List.of(List.of("treasury", "<계정>"), List.of("<금액>"), List.of("<사유>")),
                        "withdraw", List.of(List.of("treasury", "<계정>"), List.of("<금액>"), List.of("<사유>")),
                        "transfer", List.of(List.of("treasury", "<계정>"), List.of("<계정>"), List.of("<금액>"),
                                List.of("<사유>"))))),
                Map.entry("크레딧", at()),
                Map.entry("shkcredit", sub(Map.of(
                        "status", List.of(List.of(PLAYER)),
                        "give", List.of(List.of(PLAYER), List.of("<금액>"), List.of("<사유>")),
                        "take", List.of(List.of(PLAYER), List.of("<금액>"), List.of("<사유>"))))),
                Map.entry("shkstore", sub(Map.of("sell", List.of(List.of(PLAYER))))),
                Map.entry("shkjob", sub(Map.of(
                        "seats", List.of(),
                        "start", List.of(List.of(PLAYER)),
                        "stop", List.of(List.of(PLAYER))))),
                Map.entry("알바", sub(Map.of("그만두기", List.of()))),
                Map.entry("shkstorage", sub(Map.of(
                        "open", List.of(List.of(PLAYER), SITES),
                        "expand", List.of(List.of(PLAYER), SITES),
                        "status", List.of(List.of(PLAYER)),
                        "grant", List.of(List.of(PLAYER), SITES, List.of("1", "6"))))),
                Map.entry("shkmap", sub(Map.of(
                        "pos1", List.of(), "pos2", List.of(), "zone", List.of(), "spawn", List.of(),
                        "entry", List.of(), "exit", List.of(), "clear", List.of(),
                        "plot", List.of(List.of("<ID>")),
                        "pen", List.of(List.of("<ID>"), List.of("chicken", "pig", "cow"), List.of("3", "4"))))),
                Map.entry("shkmarket", sub(Map.of(
                        "status", List.of(),
                        "reset", List.of(List.of("<status의 version>"), List.of("<사유>")),
                        "trip", List.of(List.of("<사유>"))))),
                Map.entry("shkstop", at(List.of("cancel", "status", "<사유>"))),
                Map.entry("shkdev", sub(Map.of(
                        "give", List.of(List.of("shktown:slaughter_ticket"), List.of("1", "16", "64")),
                        "fill", List.of(),
                        "empty", List.of(),
                        "money", List.of(List.of("set", "add", "take"), List.of("1000", "100000")),
                        "grade", List.of(List.of("woodcutting", "mining", "fishing", "farming", "gathering", "skinning"),
                                List.of("9", "8", "7", "6", "5", "4", "3", "2", "1"), List.of("0", "1000")),
                        "reset-daily", List.of()))),
                Map.entry("shktown-tutorial-complete", at(List.of(PLAYER))));
        tabs.forEach((name, completer) -> {
            var command = plugin.getCommand(name);
            if (command == null) {
                plugin.getLogger().warning("탭 완성 등록 실패 (plugin.yml에 없는 명령): " + name);
            } else {
                command.setTabCompleter(completer);
            }
        });
    }

    /** 인자 위치마다 후보 목록을 준다 (첫 인자, 둘째 인자, ...). */
    @SafeVarargs
    private static TabCompleter at(List<String>... positions) {
        return (sender, command, alias, args) -> {
            int index = args.length - 1;
            return index < positions.length ? filter(sender, positions[index], args[index]) : List.of();
        };
    }

    /** 첫 인자가 하위 명령이고, 이후 인자별 후보는 하위 명령마다 다른 경우. */
    private static TabCompleter sub(Map<String, List<List<String>>> subs) {
        BiFunction<CommandSender, String[], List<String>> complete = (sender, args) -> {
            if (args.length == 1) {
                return filter(sender, new ArrayList<>(subs.keySet()), args[0]);
            }
            var positions = subs.get(args[0]);
            int index = args.length - 2;
            return positions != null && index < positions.size() ? filter(sender, positions.get(index), args[args.length - 1]) : List.of();
        };
        return (sender, command, alias, args) -> complete.apply(sender, args);
    }

    private static List<String> filter(CommandSender sender, List<String> candidates, String typed) {
        var result = new ArrayList<String>();
        for (var candidate : candidates) {
            if (candidate.equals(PLAYER)) {
                Bukkit.getOnlinePlayers().stream().map(Player::getName).forEach(result::add);
            } else {
                result.add(candidate);
            }
        }
        String prefix = typed.toLowerCase();
        result.removeIf(item -> !item.toLowerCase().startsWith(prefix));
        return result;
    }
}
