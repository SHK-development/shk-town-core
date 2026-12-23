package kr.shkworld.shktown.command;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * 모든 명령의 탭 완성을 한곳에서 등록한다. 실행기(Executor) 등록과 독립이므로 기능이 꺼져 있어도 안전하다.
 * 새 명령을 추가하면 {@link #register}의 목록에 한 줄을 더한다. 인자 위치별 후보는 {@link #at}로 선언한다.
 */
public final class CommandTabs {
    private static final String PLAYER = "@player";
    private static final List<String> LIFE_LICENSES = List.of("woodcutting", "mining", "fishing", "farming", "skinning");
    /** 이 위치부터 끝까지가 사유 자리임을 나타내는 후보의 머리말. 뒤에 행위 키가 붙는다 ({@link #reason}). */
    private static final String REASON = "@reason:";
    /** 대표 사유 (config admin-audit.reasons). 등록 전·단위 테스트에서는 비어 있다. */
    private static volatile kr.shkworld.shktown.core.audit.AdminReasons reasons =
            new kr.shkworld.shktown.core.audit.AdminReasons(Map.of());
    private static final List<String> SITES = java.util.Arrays.stream(kr.shkworld.shktown.core.storage.StorageSite.values())
            .map(kr.shkworld.shktown.core.storage.StorageSite::id).toList();

    private CommandTabs() {}

    /** 인자를 받지 않는 명령. 등록하지 않으면 서버가 접속 중인 플레이어 이름을 후보로 보여 준다. */
    private static final List<String> NO_ARGUMENTS = List.of();

    /** /shkpro가 받는 전문 라이센스 ID = 전문 분류 라이센스 전체. */
    private static final List<String> PROFESSIONS = java.util.Arrays.stream(kr.shkworld.shktown.core.license.LicenseType.values())
            .filter(type -> type.getCategory() == kr.shkworld.shktown.core.license.LicenseCategory.PROFESSIONAL)
            .map(kr.shkworld.shktown.core.license.LicenseType::getId).toList();
    /** /shkpro grade가 받는 등급 코드 (이름도 받지만 탭에는 입력하기 쉬운 코드만). */
    private static final List<String> PROFESSIONAL_GRADES = java.util.Arrays.stream(kr.shkworld.shktown.core.license.ProfessionalGrade.values())
            .map(kr.shkworld.shktown.core.license.ProfessionalGrade::code).toList();

    /**
     * 이 플러그인이 plugin.yml에 선언한 모든 명령의 탭 완성 (예외: 글꼴·shkui는 PlayerFont, 설정은 SettingsMenu, shkdev는
     * DevCommands가 직접 등록 — shkdev 후보는 CraftEngine 등록 아이템 등 서버 상태에서 만든다. 공무·shkcivil은
     * CivilCommands가 직접 등록 — 후보가 civil-service.yml의 기관·직급에서 나온다. 119는 EmergencyCommands가 직접 등록 — 후보가 접속자 이름. 경찰이동은 PoliceTeleportCommand가 직접 등록 — 후보가 locations.yml에서 풀린 시설 ID. 경찰장비는 PoliceGearCommand가 직접 등록 — 후보가 civil-service.yml 장비 ID. shktransit은 TransitCommands가 직접 등록 — 후보가 노선 설정의 역 ID. 전당포는 PawnCommand가 직접 등록 — 후보가 pawnshop.yml 품목·플레이어의 현금다발).
     * shktown은 ReloadCommand가 직접 등록한다 (설정 이름 후보). shkmap은 MapSetupCommands가 직접 등록한다 (저장된 위치 ID 후보).
     * 후보는 실제로 입력할 수 있는 값만 둔다. {@code <사유>}처럼 설명용 자리표시 문자열은 후보로 넣지 않는다.
     */
    public static final java.util.Set<String> EXTERNALLY_REGISTERED = java.util.Set.of("글꼴", "shkui", "설정", "shkdev", "공무", "shkcivil", "경찰무전", "시청무전", "119", "구급", "경찰이동", "경찰장비", "교통", "shkmaint", "shktransit", "전당포", "shktown", "shkmap");

    static Map<String, TabCompleter> completers() {
        return Map.ofEntries(
                Map.entry("벌목", at(List.of("도끼구매"))),
                Map.entry("채광", at(List.of("곡괭이구매"))),
                Map.entry("낚시", at(List.of("낚싯대구매"))),
                Map.entry("농사", at(List.of("낫구매", "라이센스구매"))),
                Map.entry("도축", at(List.of("칼구매", "라이센스구매"))),
                Map.entry("벌목승급", at()),
                Map.entry("채광승급", at()),
                Map.entry("낚시승급", at()),
                Map.entry("농사승급", at()),
                Map.entry("도축승급", at()),
                Map.entry("낚시교환", at()),
                Map.entry("벌목교환", at(List.of("나무열매", "묘목", "버섯"))),
                Map.entry("채광교환", at(List.of("유황", "자수정"))),
                Map.entry("벌목납품", at(List.of("E", "D", "C"))),
                Map.entry("채광납품", at(List.of("석탄", "구리", "철"))),
                Map.entry("낚시납품", at(List.of("농어", "잉어", "연어"))),
                Map.entry("농사보호", at(List.of("켜기", "끄기"))),
                Map.entry("라이센스", at(List.of("승급"),
                        kr.shkworld.shktown.command.license.LicenseNotebookCommand.JOBS)),
                Map.entry("농지", at(List.of("서류구매"), List.of("1", "2"))),
                Map.entry("농지관리", sub(Map.of(
                        "정보", List.of(),
                        "회수", List.of(List.of(), reason("farming.revoke"))))),
                Map.entry("도축장", sub(Map.of(
                        "정보", List.of(),
                        "나가기", List.of(),
                        "입장권구매", List.of(List.of("기본", "추가"), List.of("1", "5", "10")),
                        "입장", List.of(List.of("닭", "돼지", "소"))))),
                Map.entry("도축장관리", sub(Map.of(
                        "도전권지급", List.of(List.of(PLAYER), List.of("1", "5"), reason("slaughter.grant")),
                        "입장초기화", List.of(List.of(PLAYER), reason("slaughter.reset"))))),
                Map.entry("목공", at(List.of("정보", "라이센스구매", "승급"))),
                Map.entry("제련", at(List.of("정보", "라이센스구매", "승급"))),
                Map.entry("제작", at(List.of("정보", "라이센스구매", "승급"))),
                Map.entry("재활용", at(List.of("정보", "라이센스구매", "승급"))),
                Map.entry("요리", at(List.of("정보", "라이센스구매", "승급"))),
                Map.entry("절도", at(List.of("정보", "라이센스구매", "승급"))),
                Map.entry("감정", at(List.of("정보", "라이센스구매", "승급"))),
                Map.entry("전문라이센스", at(List.of("해제", "슬롯확장"),
                        List.of("목공", "제련", "제작", "재활용", "요리", "절도", "감정", "확인"),
                        List.of("확인"))),
                Map.entry("작업대", at(List.of("상태", "레시피", "즐겨찾기", "시작", "중단", "닫기"))),
                Map.entry("shkworkbench", sub(Map.of(
                        "open", List.of(List.of(PLAYER), List.of(), List.of("menu", "none")),
                        "close", List.of(List.of(PLAYER)),
                        "here", List.of(),
                        "list", List.of()))),
                Map.entry("shkpro", sub(Map.of(
                        "grant", List.of(List.of(PLAYER), PROFESSIONS, reason("license.pro-grant")),
                        "certificate", List.of(List.of(PLAYER), PROFESSIONS, reason("license.pro-certificate")),
                        "equip", List.of(List.of(PLAYER), PROFESSIONS, reason("license.pro-equip")),
                        "unequip", List.of(List.of(PLAYER), PROFESSIONS, reason("license.pro-unequip")),
                        "grade", List.of(List.of(PLAYER), PROFESSIONS, PROFESSIONAL_GRADES, reason("license.pro-grade")),
                        "xp", List.of(List.of(PLAYER), PROFESSIONS, List.of("+100", "-100"), reason("license.pro-xp")),
                        "revoke", List.of(List.of(PLAYER), PROFESSIONS, reason("license.pro-revoke")),
                        "info", List.of(List.of(PLAYER), PROFESSIONS)))),
                Map.entry("shkshopqty", at()),
                Map.entry("shktransitqty", at()),
                Map.entry("shkshoptrade", at()),
                Map.entry("장비", at(List.of("착용", "해제"), Arrays.stream(kr.shkworld.shktown.core.equipment.EquipSlot.values())
                        .map(kr.shkworld.shktown.core.equipment.EquipSlot::label).toList())),
                Map.entry("선물함", at(List.of("목록", "받기", "모두받기"))),
                Map.entry("시청", at(List.of("주간"), List.of("기록"), List.of("지난주"))),
                Map.entry("시청도움", at(List.of("취소"))),
                Map.entry("시청주문", at(List.of("확인", "취소"))),
                Map.entry("시청창고", at()),
                Map.entry("119주문", at(List.of("확인", "취소"))),
                Map.entry("119창고", at()),
                Map.entry("shkgift", sub(Map.of(
                        "give", List.of(List.of("all", PLAYER), List.of(), List.of(), reason("gift.give")),
                        "list", List.of()))),
                Map.entry("shkxp", sub(Map.of("normalize", List.of(List.of("apply"), reason("xp.normalize"))))),
                Map.entry("shklicense", sub(Map.of(
                        "give", List.of(List.of(PLAYER), LIFE_LICENSES, reason("license.give")),
                        "grade", List.of(List.of(PLAYER), LIFE_LICENSES, List.of("1", "5", "9"), reason("license.grade")),
                        "xp", List.of(List.of(PLAYER), LIFE_LICENSES, List.of("+100", "-100"), reason("license.xp")),
                        "revoke", List.of(List.of(PLAYER), LIFE_LICENSES, reason("license.revoke")),
                        "info", List.of(List.of(PLAYER))))),
                // 아래 둘은 하위 명령마다 권한이 다르다. 권한 없는 하위 명령은 후보에서 뺀다.
                Map.entry("shktx", sub(Map.of(
                        "pending", List.of(),
                        "inspect", List.of(),
                        "cancel", List.of(List.of(), List.of("compensated"), reason("tx.cancel")),
                        "promote", List.of(List.of(), List.of("materials_settled"), reason("tx.promote"))),
                        Map.of("pending", "shktown.economy.inspect", "inspect", "shktown.economy.inspect",
                                "cancel", "shktown.economy.resolve", "promote", "shktown.economy.resolve.promote"))),
                Map.entry("shkmarket", sub(Map.of(
                        "status", List.of(),
                        "reset", List.of(List.of(), reason("market.reset")),
                        "trip", List.of(reason("market.trip"))),
                        Map.of("status", "shktown.market.inspect", "reset", "shktown.market.reset",
                                "trip", "shktown.market.reset"))),
                Map.entry("shktreasury", sub(Map.of(
                        "status", List.of(),
                        "shop", List.of(),
                        "log", List.of(List.of("treasury"), List.of("10", "50")),
                        "open", List.of(List.of(), List.of(), reason("treasury.open")),
                        "deposit", List.of(List.of("treasury"), List.of(), reason("treasury.deposit")),
                        "withdraw", List.of(List.of("treasury"), List.of(), reason("treasury.withdraw")),
                        "transfer", List.of(List.of("treasury"), List.of("treasury"), List.of(),
                                reason("treasury.transfer"))))),
                Map.entry("크레딧", at()),
                Map.entry("송금", at(List.of(PLAYER, "확인"))),
                Map.entry("거래내역", at()),
                Map.entry("폰", at()),
                Map.entry("엔더창고", at()),
                Map.entry("연락처", at(List.of("추가", "삭제", "차단", "차단해제"), List.of(PLAYER))),
                Map.entry("문자", at(List.of(PLAYER))),
                Map.entry("문자함", at()),
                Map.entry("내비", sub(Map.of(
                        "취소", List.of(),
                        "nearest", List.of(List.of("taxi", "bus", "train", "delivery", "shop", "public", "storage",
                                "parttime"))))),
                Map.entry("shknav", sub(Map.of("reload", List.of(reason("nav.reload")), "list", List.of()))),
                // 출발·도착 후보는 실제 정거장 목록이라 TransitCommands가 켜질 때 자기 탭 완성으로 바꿔 건다.
                Map.entry("공지", at()),
                Map.entry("알바현황", at()),
                Map.entry("shknotice", sub(Map.of("reload", List.of(reason("notice.reload"))))),
                Map.entry("shktime", sub(Map.of("reload", List.of(reason("time.reload"))))),
                Map.entry("프리미엄", at(List.of("구매"), List.of("확인"))),
                Map.entry("가방", at()),
                Map.entry("크레딧상점", at(kr.shkworld.shktown.core.credit.CreditProduct.defaults().stream()
                        .map(kr.shkworld.shktown.core.credit.CreditProduct::key).toList(), List.of("확인"))),
                Map.entry("shkpremium", sub(Map.of(
                        "give", List.of(List.of(PLAYER), List.of("30"), reason("premium.give")),
                        "info", List.of(List.of(PLAYER))))),
                Map.entry("shkbank", sub(Map.of(
                        "balance", List.of(List.of(PLAYER)),
                        "pending", List.of(),
                        "resolve", List.of(List.of(), List.of("deposited", "refund"), reason("bank.resolve")),
                        "reward", List.of(List.of(PLAYER), List.of(), List.of("vote", "admin"), reason("bank.reward")),
                        "take", List.of(List.of(PLAYER), List.of(), reason("bank.take"))))),
                Map.entry("shkcredit", sub(Map.of(
                        "status", List.of(List.of(PLAYER)),
                        "give", List.of(List.of(PLAYER), List.of(), reason("credit.give")),
                        "take", List.of(List.of(PLAYER), List.of(), reason("credit.take"))))),
                Map.entry("shkstore", sub(Map.of("sell", List.of(List.of(PLAYER))))),
                Map.entry("shkpawn", sub(Map.of("open", List.of(List.of(PLAYER))))),
                Map.entry("shkrepair", sub(Map.of("open", List.of(List.of("station", "merchant", "police", "medical", "cityhall", "broadcast"), List.of(PLAYER))))),
                Map.entry("shkequip", sub(Map.of("show", List.of(List.of(PLAYER)),
                        "give", List.of(List.of(PLAYER), List.of(), reason("equipment.give")),
                        "durability", List.of(List.of(PLAYER), List.of("10"), List.of("10"), reason("equipment.durability"))))),
                Map.entry("shkvitals", sub(Map.of("get", List.of(List.of(PLAYER)),
                        "set", List.of(List.of(PLAYER), List.of("health", "hunger", "thirst"), List.of("100", "50", "0"), reason("vitals.set")),
                        "buff", List.of(List.of(PLAYER), List.of(), List.of(), reason("vitals.buff")), "buffs", List.of(List.of(PLAYER))))),
                Map.entry("shktheft", sub(Map.of("list", List.of(), "add", List.of(reason("theft.add")),
                        "remove", List.of(reason("theft.remove")), "void", List.of(List.of(PLAYER), reason("theft.void"))))),
                Map.entry("shkjob", sub(Map.of(
                        "seats", List.of(),
                        "start", List.of(List.of(PLAYER)),
                        "stop", List.of(List.of(PLAYER), reason("job.stop"))))),
                Map.entry("알바", at(List.of("그만두기"))),
                Map.entry("shkstorage", sub(Map.of(
                        "open", List.of(List.of(PLAYER), SITES),
                        "expand", List.of(List.of(PLAYER), SITES),
                        "status", List.of(List.of(PLAYER)),
                        "grant", List.of(List.of(PLAYER), SITES, List.of("1", "6"), reason("storage.grant"))))),
                Map.entry("shkstop", stopTabs()),
                Map.entry("shkgm", gm()),
                // 서버 콘솔 전용이므로 사람이 칠 일이 없다. 플레이어 이름도 후보로 보이지 않는다.
                Map.entry("shktown-tutorial-complete", at()));
    }

    /** /shkstop: 첫 인자가 하위 명령(cancel·status)이 아니면 거기서부터 종료 사유다 ({@code /shkstop <사유...>}). */
    private static TabCompleter stopTabs() {
        var subs = sub(Map.of(
                "cancel", List.of(reason("stop.cancel")),
                "status", List.of()));
        return (sender, command, alias, args) -> {
            if (args.length > 1 && (args[0].equals("cancel") || args[0].equals("status"))) {
                return subs.onTabComplete(sender, command, alias, args);
            }
            var out = new ArrayList<String>();
            if (args.length == 1) {
                out.addAll(subs.onTabComplete(sender, command, alias, args));
            }
            out.addAll(reasons.complete("stop.start", args, 0));
            return out;
        };
    }

    /** 사유 자리에 보여 줄 대표 사유를 바꾼다 (등록 시, 단위 테스트). */
    static void useReasons(kr.shkworld.shktown.core.audit.AdminReasons adminReasons) {
        reasons = adminReasons;
    }

    /** 관리 명령의 사유 자리 (POL-101). 이 위치부터 끝까지 그 행위의 대표 사유를 제안한다. */
    private static List<String> reason(String action) {
        return List.of(REASON + action);
    }

    public static void register(JavaPlugin plugin, kr.shkworld.shktown.core.audit.AdminReasons adminReasons) {
        useReasons(adminReasons);
        completers().forEach((name, completer) -> {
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
        var list = List.of(positions);
        return (sender, command, alias, args) -> complete(sender, list, args, 0);
    }

    /** /shkgm: 첫 인자는 플레이어 이름 또는 하위 명령, storage는 장소, lookup은 플레이어 이름 (T-CORE-037). */
    /** GM 화면 동작 ID (config gm.actions). GM 화면이 켜질 때 정한다. */
    private static volatile List<String> gmActions = List.of();

    public static void useGmActions(List<String> ids) {
        gmActions = List.copyOf(ids);
    }

    private static TabCompleter gm() {
        var subcommands = List.of(PLAYER, "lookup", "refresh", "bag", "storage", "ender", "act", "reason", "confirm", "cancel");
        return (sender, command, alias, args) -> switch (args.length) {
            case 1 -> filter(sender, subcommands, args[0]);
            case 2 -> switch (args[0].toLowerCase(java.util.Locale.ROOT)) {
                case "storage" -> filter(sender, SITES, args[1]);
                case "lookup" -> filter(sender, List.of(PLAYER), args[1]);
                case "act" -> filter(sender, gmActions, args[1]);
                case "reason" -> filter(sender, List.of("1", "2", "3", "type"), args[1]);
                default -> List.<String>of();
            };
            default -> List.of();
        };
    }

    /** 첫 인자가 하위 명령이고, 이후 인자별 후보는 하위 명령마다 다른 경우. */
    private static TabCompleter sub(Map<String, List<List<String>>> subs) {
        return sub(subs, Map.of());
    }

    /** {@code permissions}에 적힌 하위 명령은 그 권한이 있는 사람에게만 후보로 보인다. */
    private static TabCompleter sub(Map<String, List<List<String>>> subs, Map<String, String> permissions) {
        return (sender, command, alias, args) -> {
            if (args.length == 1) {
                var names = new ArrayList<String>();
                subs.keySet().stream().sorted().filter(name -> allowed(sender, permissions, name)).forEach(names::add);
                return filter(sender, names, args[0]);
            }
            var positions = subs.get(args[0]);
            if (positions == null || !allowed(sender, permissions, args[0])) {
                return List.of();
            }
            return complete(sender, positions, args, 1);
        };
    }

    /** {@code args[first]}부터 위치별 후보를 고른다. 사유 자리에 닿으면 그 뒤는 모두 사유 완성이다. */
    private static List<String> complete(CommandSender sender, List<List<String>> positions, String[] args, int first) {
        int index = args.length - 1 - first;
        for (int i = 0; i < positions.size() && i <= index; i++) {
            var position = positions.get(i);
            if (position.size() == 1 && position.get(0).startsWith(REASON)) {
                return reasons.complete(position.get(0).substring(REASON.length()), args, first + i);
            }
        }
        return index < positions.size() ? filter(sender, positions.get(index), args[args.length - 1]) : List.of();
    }

    private static boolean allowed(CommandSender sender, Map<String, String> permissions, String sub) {
        var permission = permissions.get(sub);
        return permission == null || sender.hasPermission(permission);
    }

    private static List<String> filter(CommandSender sender, List<String> candidates, String typed) {
        var result = new ArrayList<String>();
        for (var candidate : candidates) {
            if (candidate.equals(PLAYER)) {
                // 서버가 없는 환경(단위 테스트)에서는 플레이어 후보가 없다.
                if (Bukkit.getServer() != null) {
                    Bukkit.getOnlinePlayers().stream().map(Player::getName).forEach(result::add);
                }
            } else {
                result.add(candidate);
            }
        }
        String prefix = typed.toLowerCase();
        result.removeIf(item -> !item.toLowerCase().startsWith(prefix));
        return result;
    }
}
