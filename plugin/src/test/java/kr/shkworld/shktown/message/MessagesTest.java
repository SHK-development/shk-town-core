package kr.shkworld.shktown.message;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesTest {
    /** 코드의 문구 키 리터럴. common.*, living.*, 작업대 화면 문구 workbench.menu.*. */
    private static final Pattern KEY = Pattern.compile(
            "\"((?:common|living)\\.[a-z][a-z.-]*|workbench\\.menu\\.[a-z][a-z-]*)\"");
    private static final Messages DEFAULTS = Messages.defaults();

    /** 테스트 클래스패스의 Adventure 버전이 섞여 있어 PlainTextComponentSerializer 대신 직접 이어 붙인다. */
    private static String plain(String key, Object... placeholders) {
        var out = new StringBuilder();
        append(DEFAULTS.get(key, placeholders), out);
        return out.toString();
    }

    private static void append(Component component, StringBuilder out) {
        if (component instanceof TextComponent text) {
            out.append(text.content());
        }
        component.children().forEach(child -> append(child, out));
    }

    @Test
    void everyKeyUsedInCodeExistsInDefaultMessages() throws IOException {
        var missing = new TreeSet<String>();
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var matcher = KEY.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    if (!DEFAULTS.keys().contains(matcher.group(1))) {
                        missing.add(matcher.group(1) + " (" + file.getFileName() + ")");
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "messages.yml에 없는 키: " + missing);
    }

    @Test
    void 구매_차단_안내는_이유와_돈이_빠지지_않았음을_말한다() {
        // POLICIES-POL-087 (D-021 A): 차단될 때 플레이어에게 이유와 돈이 빠지지 않았음을 안내한다.
        var text = plain("common.purchase-unavailable");
        assertTrue(text.contains("결제 확인 기능을 쓸 수 없어"), text);
        assertTrue(text.contains("돈은 빠지지 않았습니다"), text);
        assertFalse(kr.shkworld.shktown.service.economy.ItemPurchases.usable(null));
    }

    @Test
    void 하드코딩에서_옮긴_문구가_있고_기본_거절_문구와_같다() {
        // ServiceGate는 Core(JDK 전용)라 문구 파일을 못 읽어 기본값을 따로 갖는다. 기본값과 문구 파일이 어긋나지 않게 한다.
        assertEquals(kr.shkworld.shktown.core.common.ServiceGate.DEFAULT_REFUSAL, plain("common.draining"));
        assertEquals("농사 기능이 준비되지 않았습니다.", plain("living.farming.guard-inactive"));
        assertEquals("낚시 기능이 준비되지 않았습니다.", plain("living.fishing.guard-inactive"));
        assertEquals("상점 거래가 일시 중단됐습니다. 운영진이 확인 중입니다.", plain("market.refusal-paused"));
        assertEquals("가격 면제 권한이 있어 구매할 수 없습니다. ultimateshop.bypassprice 권한을 꺼 주세요.",
                plain("market.refusal-free-price"));
    }

    @Test
    void 숫자로_넘긴_값에는_쉼표가_붙고_번호는_그대로다() {
        assertTrue(plain("credit.balance", "balance", 1500L).contains("1,500 CD"));
        assertTrue(plain("credit.balance", "balance", new java.math.BigDecimal("12000.00")).contains("12,000 CD"));
        assertTrue(plain("transit-use.bus.board-command", "id", 1234).endsWith(" 1234"));
    }

    @Test
    void 작업대_화면에서_옮긴_조합_문구가_예전_글자와_같다() {
        // T-CORE-023: 하드코딩 조합 문구를 자리표시자로 옮겼다. 보이는 글자는 그대로여야 한다.
        assertEquals("5/2", plain("workbench.menu.recipe-input", "count", 2, "have", 5));
        assertEquals("0-3개", plain("workbench.menu.output-amount", "amount", "0-3"));
        assertEquals("1.5 / 10.0초", plain("workbench.menu.progress", "elapsed", "1.5", "cycle", "10.0"));
        assertEquals("+2%p", plain("workbench.menu.reward-bonus-value", "bonus", "2"));
        assertEquals("구리주괴 5/3", plain("workbench.menu.input", "item", "구리주괴", "have", 5, "count", 3));
        assertEquals("1,000원", plain("workbench.menu.recipe-fee-value", "fee", 1000L));
        assertEquals("[잠김] 의자", plain("workbench.menu.recipe-locked", "recipe", "의자"));
        assertEquals("★ ", plain("workbench.menu.favorite-mark"));
        assertEquals("2 / 3", plain("workbench.menu.page", "page", 2, "pages", 3));
    }

    @Test
    void 작업대_상태마다_문구가_있고_상태줄에_끼워진다() {
        // /작업대 상태는 workbench.state.<상태 소문자>를 쓴다. 상태가 늘면 문구도 함께 추가해야 키 이름이 그대로 보이지 않는다.
        for (var state : kr.shkworld.shktown.core.workbench.Production.State.values()) {
            assertTrue(DEFAULTS.keys().contains("workbench.state." + state.name().toLowerCase(java.util.Locale.ROOT)),
                    "작업대 상태 문구 없음: " + state);
        }
        // 작업대를 쓰는 직업마다 동작 이름이 있어야 "제작 시작"처럼 읽힌다
        for (var job : java.util.List.of("crafting", "woodworking", "smelting", "recycling", "cooking")) {
            assertTrue(DEFAULTS.keys().contains("workbench.action." + job), "동작 이름 없음: " + job);
        }
        assertEquals("목공 작업대, 레시피 의자, 가공 중, 완성 3개, 실패 1개",
                plain("workbench.status", "station", "목공", "recipe", "의자",
                        "state", DEFAULTS.get("workbench.state.running", "action", DEFAULTS.get("workbench.action.woodworking")), "produced", 3, "failed", 1));
    }

    @Test
    void 키_이름이_YAML_불리언_낱말이_아니고_개인_설정_문구가_있다() {
        // YAML 1.1은 on/off/yes/no 키를 true/false로 읽어 키가 사라진다 (prefs.off가 실제로 그랬다).
        var booleanWords = java.util.Set.of("on", "off", "yes", "no", "true", "false", "y", "n");
        for (var key : DEFAULTS.keys()) {
            for (var part : key.split("\\.")) {
                assertTrue(!booleanWords.contains(part.toLowerCase()), "YAML 불리언으로 읽히는 키 이름: " + key);
            }
        }
        for (var key : new String[]{"prefs.turned-on", "prefs.turned-off", "prefs.save-failed", "settings.unknown"}) {
            assertTrue(DEFAULTS.keys().contains(key), key);
        }
        for (var name : new String[]{"hud", "bgm", "sfx", "hints"}) {
            assertTrue(DEFAULTS.keys().contains("prefs." + name + ".title"), name);
            assertTrue(DEFAULTS.keys().contains("prefs." + name + ".desc"), name);
        }
    }

    @Test
    void everyDefaultTemplateIsValidMiniMessage() {
        // get()은 해석할 수 없는 문구면 예외를 낸다. 빈 문구도 막는다.
        for (var key : DEFAULTS.keys()) {
            assertTrue(!plain(key).isBlank(), key);
        }
    }

    @Test
    void escapedAnglesAndPlaceholdersRenderOriginalText() {
        assertEquals("사용법: /벌목 <STATUS|BUY>", plain("living.job.usage", "command", "벌목", "choices", "STATUS|BUY"));
        assertEquals("사용법: /농지관리 정보 <농지ID>, /농지관리 회수 <농지ID> <사유...>", plain("living.farming.admin-usage"));
        assertEquals("벌목 3급 · 120 XP", plain("living.job.status", "job", "벌목", "grade", 3, "xp", 120));
        // 2차 검수: 튜토리얼 안내는 실제 지급한 라이센스만 보여 주고 농사·도축을 적지 않는다
        var completed = plain("tutorial.completed", "licenses", "벌목·채광·낚시");
        assertTrue(completed.contains("생활 라이센스(벌목·채광·낚시)를 받았습니다"), completed);
        assertFalse(completed.contains("농사") || completed.contains("도축"), completed);
        assertFalse(plain("tutorial.completed-none").contains("받았습니다."));
    }

    @Test
    void placeholderValuesAreNotParsedAsTags() {
        assertEquals("소유자: <red>Steve (양도 불가)", plain("living.farming.deed-lore", "owner", "<red>Steve"));
    }

    @Test
    void 문구_조각을_자리표시자로_넘기면_내용이_그대로_들어간다() {
        // CORE-12: Component를 String.valueOf로 넣으면 "TextComponentImpl{...}"가 채팅에 나왔다.
        var text = plain("prefs.turned-on", "name", DEFAULTS.get("prefs.sfx.title"));
        assertTrue(!text.contains("TextComponentImpl") && !text.contains("{"), text);
        assertTrue(text.contains(plain("prefs.sfx.title")), text);
    }

    @Test
    void missingKeyShowsKeyName() {
        assertEquals("living.none", plain("living.none"));
    }

    /** QA N4: 서버 파일이 없으면 전체 사본이 아니라 빈 덮어쓰기 파일을 만들어, 이후 JAR 문구 수정이 가려지지 않는다. */
    @Test
    void missingServerFileBecomesOverrideOnlyFileAndJarTextStaysCurrent(@org.junit.jupiter.api.io.TempDir Path folder) throws IOException {
        var logger = java.util.logging.Logger.getAnonymousLogger();
        var first = Messages.load(folder, logger);
        var created = Files.readString(folder.resolve(Messages.FILE));
        assertEquals(Messages.OVERRIDE_HEADER, created);
        assertTrue(org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(folder.resolve(Messages.FILE).toFile())
                .getKeys(true).isEmpty(), "키를 복사하지 않는다");
        var reference = Files.readString(folder.resolve(Messages.REFERENCE_FILE));
        assertTrue(reference.startsWith("# 참고용") && reference.contains("parttime:"), "참고용 전체 기본 문구");
        assertEquals(plain("parttime.not-working"), text(first, "parttime.not-working"));

        // 운영자가 적은 키만 덮고, 나머지는 JAR 값. 기존 서버 파일은 바꾸지 않는다.
        var edited = created + "parttime:\n  not-working: '쉬는 중'\n";
        Files.writeString(folder.resolve(Messages.FILE), edited, StandardCharsets.UTF_8);
        var second = Messages.load(folder, logger);
        assertEquals("쉬는 중", text(second, "parttime.not-working"));
        assertEquals(plain("parttime.already"), text(second, "parttime.already"));
        assertEquals(edited, Files.readString(folder.resolve(Messages.FILE)));
    }

    private static String text(Messages messages, String key) {
        var out = new StringBuilder();
        append(messages.get(key), out);
        return out.toString();
    }

    /** 화면이 맡은 결과는 채팅에 보내지 않고, 채팅에 남길 안내는 화면이 있어도 보낸다 (개발자 2026-12-24). */
    @Test
    void resultsTakenByTheScreenStayOutOfChat() {
        var messages = Messages.defaults();
        var chat = new java.util.ArrayList<Component>();
        var shown = new java.util.ArrayList<Component>();
        var id = java.util.UUID.randomUUID();
        var player = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.bukkit.entity.Player.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "sendMessage" -> {
                        chat.add((Component) args[0]);
                        yield null;
                    }
                    default -> null;
                });
        var open = new boolean[]{true};
        messages.onSent((who, message) -> shown.add(message));
        messages.onScreen((who, message) -> open[0]);
        messages.send(player, "common.no-permission");
        assertEquals(0, chat.size());
        messages.tell(player, "common.no-permission");
        assertEquals(1, chat.size());
        open[0] = false;
        messages.send(player, "common.no-permission");
        assertEquals(2, chat.size());
        assertEquals(3, shown.size(), "안내 칸에는 셋 다 보인다");
        open[0] = true;
        messages.tellPayment(player, id, "common.purchase-held");
        var line = new StringBuilder();
        append(chat.getLast(), line);
        assertEquals(plain("common.purchase-held") + " 거래 번호: " + id, line.toString(), "끝나지 않은 결제는 번호와 함께 남긴다");
        assertEquals(messages.get("common.purchase-held"), shown.getLast(), "좁은 화면에는 번호를 뺀다");
    }
}
