package kr.shkworld.shktown.command;

import kr.shkworld.shktown.service.civil.CivilService;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plugin.yml의 명령 선언, 탭 완성 등록, 권한 선언이 서로 어긋나지 않는지 검사한다 (QA-12~16).
 * 서버 없이 돈다. 실제 실행기 등록(setExecutor)은 서버에서만 확인할 수 있어 런타임 단계가 맡는다.
 */
class CommandDeclarationsTest {
    /** 하위 명령마다 권한이 달라 명령 전체에는 권한을 걸 수 없는 관리자 명령. 실행기와 탭 완성이 하위 명령별로 확인한다. */
    private static final Set<String> PER_SUBCOMMAND_PERMISSION = Set.of("shktx", "shkmarket");

    private static YamlConfiguration pluginYml() throws IOException {
        return YamlConfiguration.loadConfiguration(Files.newBufferedReader(
                Path.of("src/main/resources/plugin.yml"), StandardCharsets.UTF_8));
    }

    private static Set<String> declaredCommands() throws IOException {
        return new TreeSet<>(pluginYml().getConfigurationSection("commands").getKeys(false));
    }

    private static CommandSender sender(boolean allPermissions) {
        return (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(), new Class<?>[]{CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission", "isOp" -> allPermissions;
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    case "toString" -> "sender";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void everyDeclaredCommandHasATabCompleterAndNothingElseIsRegistered() throws IOException {
        // 목적: 탭 완성을 등록하지 않은 명령은 서버가 접속 중인 플레이어 이름을 후보로 보여 준다. 선언·등록 누락과 오타를 잡는다.
        var registered = new TreeSet<>(CommandTabs.completers().keySet());
        registered.addAll(CommandTabs.EXTERNALLY_REGISTERED);
        assertEquals(declaredCommands(), registered);
    }

    @Test
    void adminCommandsDeclareAPermissionSoNormalPlayersNeverSeeThem() throws IOException {
        var yml = pluginYml();
        // 권한 이름의 점(.)이 YAML 경로 구분자로 해석되므로 하위 키까지 모두 모아 비교한다.
        var permissions = yml.getConfigurationSection("permissions").getKeys(true);
        var missing = new TreeSet<String>();
        var undeclared = new TreeSet<String>();
        for (var name : declaredCommands()) {
            var section = yml.getConfigurationSection("commands." + name);
            var description = section.getString("description", "");
            boolean admin = name.startsWith("shk") || description.contains("운영진") || description.contains("관리자")
                    || description.contains("콘솔") || name.endsWith("관리");
            var permission = section.getString("permission");
            if (permission != null && !permissions.contains(permission)) {
                undeclared.add(name + " -> " + permission);
            }
            // shkdev는 config 스위치로 막히지만 권한도 건다.
            if (admin && permission == null && !PER_SUBCOMMAND_PERMISSION.contains(name)) {
                missing.add(name);
            }
        }
        assertTrue(undeclared.isEmpty(), "permissions에 선언되지 않은 권한: " + undeclared);
        assertTrue(missing.isEmpty(), "permission이 없는 관리자 명령: " + missing);
    }

    @Test
    void theCityHallDutyNodeIsOffForEveryoneIncludingOps() throws IOException, InvalidDescriptionException {
        // 목적: 근무 노드가 선언되지 않거나 default가 op이면 출근하지 않은 OP도 근무 중으로 판정된다 (QA 12회차 L2 프로브).
        // CivilService는 출근 때 shktown.civil.<기관>.duty를 붙이고, 시청 기능은 cityhall.staff-permission으로 그것을 본다.
        var config = YamlConfiguration.loadConfiguration(Files.newBufferedReader(
                Path.of("src/main/resources/config.yml"), StandardCharsets.UTF_8));
        var node = config.getString("cityhall.staff-permission");
        assertEquals(CivilService.NODE + "cityhall.duty", node, "근무 판정 노드와 출근 때 붙이는 노드가 다름");
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/plugin.yml"), StandardCharsets.UTF_8)) {
            var duty = new PluginDescriptionFile(reader).getPermissions().stream()
                    .filter(permission -> permission.getName().equals(node)).findFirst().orElseThrow();
            assertEquals(PermissionDefault.FALSE, duty.getDefault());
            assertFalse(duty.getDefault().getValue(true), "OP도 출근 전에는 근무 중이 아니어야 함");
        }
    }

    @Test
    void completionsNeverContainPlaceholderText() {
        // 목적: <사유>·<금액> 같은 설명용 문구가 탭으로 인자에 들어가 그대로 실행되는 것을 막는다.
        var bad = new TreeSet<String>();
        for (var entry : CommandTabs.completers().entrySet()) {
            walk(entry.getKey(), entry.getValue(), true, (path, candidates) -> {
                for (var candidate : candidates) {
                    if (candidate.contains("<") || candidate.contains(">") || candidate.contains("[") || candidate.isBlank()) {
                        bad.add(entry.getKey() + " " + path + " -> " + candidate);
                    }
                }
            });
        }
        assertTrue(bad.isEmpty(), "자리표시 문구가 후보에 있음: " + bad);
    }

    @Test
    void commandsWithoutArgumentsSuggestNothing() {
        // 목적: 인자 없는 명령에 플레이어 이름 같은 엉뚱한 후보가 나오지 않는다.
        var completers = CommandTabs.completers();
        for (var name : List.of("크레딧", "벌목승급", "채광승급", "낚시승급", "농사승급", "도축승급", "낚시교환",
                "shktown-tutorial-complete", "shkshopqty", "shkshoptrade",
                "shknpc", "shkdeliver", "벌목", "벌목교환", "채광교환", "농지", "경찰장비")) {
            assertTrue(complete(completers.get(name), true, "").isEmpty(), name);
            assertTrue(complete(completers.get(name), true, "x", "").isEmpty(), name + " 둘째 인자");
        }
    }

    @Test
    void subcommandsRequiringPermissionAreHiddenFromSendersWithout() {
        // 목적: 권한 없는 사람에게 관리자 하위 명령 후보를 보이지 않는다 (shktx·shkmarket은 하위 명령마다 권한이 다르다).
        var completers = CommandTabs.completers();
        for (var name : List.of("shktx", "shkmarket")) {
            assertTrue(complete(completers.get(name), false, "").isEmpty(), name + " 권한 없음");
            assertTrue(!complete(completers.get(name), true, "").isEmpty(), name + " 권한 있음");
        }
    }

    @Test
    void completionFiltersByTypedPrefix() {
        var completers = CommandTabs.completers();
        assertEquals(List.of("승급"), complete(completers.get("목공"), true, "승"));
        assertEquals(List.of("나가기"), complete(completers.get("도축장"), true, "나"));
        assertEquals(List.of(), complete(completers.get("도축장"), true, "입"), "NPC 창에서만 하는 거래는 후보가 아니다");
    }

    private static List<String> complete(TabCompleter completer, boolean allPermissions, String... args) {
        return completer.onTabComplete(sender(allPermissions), null, "x", args);
    }

    /** 후보를 따라 인자를 하나씩 늘리며 (최대 4번째 인자) 각 단계의 후보를 검사한다. */
    private static void walk(String command, TabCompleter completer, boolean allPermissions,
                             java.util.function.BiConsumer<String, List<String>> visitor) {
        var queue = new ArrayDeque<List<String>>();
        queue.add(List.of());
        while (!queue.isEmpty()) {
            var prefix = queue.poll();
            var args = new ArrayList<>(prefix);
            args.add("");
            var candidates = complete(completer, allPermissions, args.toArray(String[]::new));
            visitor.accept(String.join(" ", prefix) + " _", candidates);
            if (prefix.size() < 3) {
                for (var candidate : candidates) {
                    var next = new ArrayList<>(prefix);
                    next.add(candidate);
                    queue.add(next);
                }
            }
        }
    }
}
