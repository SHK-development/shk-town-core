package kr.shkworld.shktown.runtimetests;

import net.milkbowl.vault.economy.Economy;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * 시나리오 실행 문맥: 메인 스레드 호출, 대기, DB·Docker 조작(격리 확인 포함), 결과 기록. 시나리오는 별도 스레드에서
 * 실행되며 Bukkit 객체는 {@link #main}으로만 만진다.
 */
final class Ctx {
    enum Status { PASS, FAIL, UNVERIFIED, DEVELOPER, OUT_OF_SCOPE }

    final RuntimeProbe plugin;
    final Properties cfg;
    final String phase;
    private final List<Map<String, Object>> results = new ArrayList<>();
    private final List<Bot> bots = new java.util.concurrent.CopyOnWriteArrayList<>();

    Ctx(RuntimeProbe plugin, Properties cfg, String phase) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.phase = phase;
        checkIsolation();
        // 가짜 플레이어에게 온 패킷을 매 틱 꺼낸다 (채팅·액션바·퇴장 문구 기록).
        Bukkit.getScheduler().runTaskTimer(plugin, () -> bots.forEach(Bot::drain), 1L, 1L);
        recordScreenNotices();
    }

    /** 화면이 맡은 안내는 채팅 패킷이 없다. Core가 화면에 넘기는 곳을 감싸 봇에 적는다. */
    @SuppressWarnings("unchecked")
    private void recordScreenNotices() {
        try {
            var core = Bukkit.getPluginManager().getPlugin("SHKTown");
            var field = core.getClass().getDeclaredField("messages");
            field.setAccessible(true);
            var messages = field.get(core);
            var screen = messages.getClass().getDeclaredField("screen");
            screen.setAccessible(true);
            var original = (java.util.function.BiPredicate<org.bukkit.entity.Player, net.kyori.adventure.text.Component>)
                    screen.get(messages);
            screen.set(messages, (java.util.function.BiPredicate<org.bukkit.entity.Player, net.kyori.adventure.text.Component>)
                    (player, message) -> {
                        boolean taken = original.test(player, message);
                        if (taken) {
                            var text = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(message);
                            bots.stream().filter(bot -> bot.id.equals(player.getUniqueId())).forEach(bot -> bot.onScreen(text));
                        }
                        return taken;
                    });
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("화면 안내를 기록할 수 없음", e);
        }
    }

    Path root() {
        return Path.of("").toAbsolutePath();
    }

    /** 서버 로그 전체 (logs/latest.log). */
    String serverLog() {
        try {
            return Files.readString(root().resolve("logs").resolve("latest.log"), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- 격리 확인 (장애 주입 전 필수) ----------

    /** 샌드박스 경로·컨테이너 이름·DB 호스트가 격리 환경인지 확인한다. 아니면 어떤 시나리오도 실행하지 않는다. */
    private void checkIsolation() {
        var root = Path.of("").toAbsolutePath().toString().replace('\\', '/');
        if (!root.contains("runtime-tests-sandbox")) {
            throw new IllegalStateException("샌드박스 경로가 아님: " + root);
        }
        for (var key : List.of("core.container", "eco.container")) {
            var name = cfg.getProperty(key, "");
            if (!name.isEmpty() && !name.startsWith("shk-rt-")) {
                throw new IllegalStateException("격리 컨테이너 이름이 아님: " + key + "=" + name);
            }
        }
        for (var key : List.of("core.url", "eco.url")) {
            var url = cfg.getProperty(key, "");
            if (!url.isEmpty() && !(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:sqlite:"))) {
                throw new IllegalStateException("로컬 격리 DB가 아님: " + key);
            }
        }
    }

    // ---------- 메인 스레드·대기 ----------

    <T> T main(Callable<T> task) {
        try {
            if (Bukkit.isPrimaryThread()) {
                return task.call(); // await 조건 안에서 다시 호출될 때 (자기 자신을 기다리는 교착 방지)
            }
            return Bukkit.getScheduler().callSyncMethod(plugin, task).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("메인 스레드 작업 실패: " + e, e);
        }
    }

    void run(Runnable task) {
        main(() -> {
            task.run();
            return null;
        });
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    void ticks(int ticks) {
        sleep(ticks * 50L);
    }

    /** 조건이 참이 될 때까지 기다린다 (조건은 메인 스레드에서 평가). */
    boolean await(BooleanSupplier condition, long timeoutMillis) {
        long end = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < end) {
            if (main(condition::getAsBoolean)) {
                return true;
            }
            sleep(100);
        }
        return main(condition::getAsBoolean);
    }

    // ---------- 가짜 플레이어 ----------

    Bot join(String name, String... permissions) {
        var bot = main(() -> Bot.join(name, Bukkit.getWorlds().getFirst(), plugin, permissions));
        bots.add(bot);
        ticks(10);
        return bot;
    }

    /** 명령 실행 후 문구 중 하나가 올 때까지 기다린다. */
    List<String> commandAny(Bot bot, String line, long timeoutMillis, String... expects) {
        run(bot::take);
        run(() -> act(bot, withReason(line)));
        await(() -> {
            for (var expect : expects) {
                if (bot.saw(expect)) {
                    return true;
                }
            }
            return false;
        }, timeoutMillis);
        ticks(4);
        return main(bot::take);
    }

    static boolean has(List<String> lines, String fragment) {
        return lines.stream().anyMatch(line -> line.contains(fragment));
    }

    List<Bot> bots() {
        return bots;
    }

    /** 명령을 실행하고 문구가 오거나 시간이 지날 때까지 기다린 뒤 받은 문구를 돌려준다. */
    List<String> command(Bot bot, String line, String expect, long timeoutMillis) {
        run(bot::take);
        run(() -> act(bot, withReason(line)));
        if (expect != null) {
            await(() -> bot.saw(expect), timeoutMillis);
        } else {
            sleep(timeoutMillis);
        }
        return main(bot::take);
    }

    /**
     * T-CORE-038 이후 관리 명령은 끝에 사유가 있어야 한다. 프로브가 사유 없이 보내던 명령에만 붙인다. 예전부터 끝에 메모를
     * 붙이던 명령(shkcredit, shktreasury, shkgift)은 그 메모가 사유로 읽히므로 그대로 둔다.
     */
    static final String ADMIN_REASON = "시험 QA프로브";
    private static final java.util.List<String> REASON_REQUIRED = java.util.List.of(
            "shkvitals set ", "shkstorage grant ", "shkjob stop ", "shkcivil 임명 ", "shkcivil 해임 ",
            "shklicense give ");

    static String withReason(String line) {
        var bare = line.startsWith("/") ? line.substring(1) : line;
        return REASON_REQUIRED.stream().anyMatch(bare::startsWith) ? line + " " + ADMIN_REASON : line;
    }

    /**
     * NPC 창에서만 하는 거래 (POLICIES-POL-093 ③). 유저가 직접 친 명령은 거절되므로 메뉴 단추처럼 콘솔의 shknpc·shkdeliver로 부른다.
     * 거절 자체는 {@code E0-npc-only}가 확인한다.
     */
    private static final java.util.regex.Pattern DEAL = java.util.regex.Pattern.compile(
            "(\\S+ (도끼|곡괭이|낚싯대|낫|칼|라이센스)구매|(벌목|채광|낚시)교환 .*|농지 서류구매 .*|도축장 (입장권구매|입장) .*|경찰장비 구매 .*|(시청|119)창고)");
    private static final java.util.Map<String, String> DELIVERY = java.util.Map.of(
            "벌목납품", "woodcutting", "채광납품", "mining", "낚시납품", "fishing");

    /** 플레이어가 한 행동 하나를 실행한다. 메인 스레드에서 부른다. */
    static void act(Bot bot, String line) {
        var words = line.split(" ", 2);
        var license = DELIVERY.get(words[0]);
        if (license != null) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "shkdeliver " + bot.player().getName() + " " + license + " " + words[1]);
        } else if (DEAL.matcher(line).matches()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "shknpc " + bot.player().getName() + " " + line);
        } else {
            bot.player().performCommand(line);
        }
    }

    void console(String line) {
        run(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), withReason(line)));
    }

    // ---------- 경제·아이템 ----------

    Economy economy() {
        return main(() -> Bukkit.getServicesManager().load(Economy.class));
    }

    double balance(Bot bot) {
        return main(() -> Bukkit.getServicesManager().load(Economy.class).getBalance(bot.player()));
    }

    void setBalance(Bot bot, double target) {
        run(() -> {
            var economy = Bukkit.getServicesManager().load(Economy.class);
            double now = economy.getBalance(bot.player());
            if (now > target) {
                economy.withdrawPlayer(bot.player(), Math.round((now - target) * 100) / 100.0);
            } else if (now < target) {
                economy.depositPlayer(bot.player(), Math.round((target - now) * 100) / 100.0);
            }
        });
    }

    static ItemStack item(String id, int amount) {
        Object definition = CraftEngineItems.byId(id);
        if (definition == null) {
            throw new IllegalStateException("미등록 CraftEngine 아이템: " + id);
        }
        // CraftEngine이 재배치한 adventure 라이브러리가 컴파일 경로에 없어 빌드 메서드는 리플렉션으로 부른다 (Core와 같은 API).
        try {
            var itemType = CraftEngineItems.class.getMethod("byId", String.class).getReturnType();
            var contextType = Class.forName("net.momirealms.craftengine.core.item.ItemBuildContext", true,
                    itemType.getClassLoader());
            var context = contextType.getMethod("empty").invoke(null);
            var stack = (ItemStack) itemType.getMethod("buildBukkitItem", contextType).invoke(definition, context);
            stack.setAmount(amount);
            return stack;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("CraftEngine 아이템 생성 실패: " + id, e);
        }
    }

    /** CraftEngine이 접속할 때 하는 것처럼 예전 아이템을 최신 정의로 갱신한다. {@link #item}과 같은 이유로 리플렉션을 쓴다. */
    static ItemStack updated(ItemStack old) {
        try {
            var loader = CraftEngineItems.class.getClassLoader();
            var managerType = Class.forName("net.momirealms.craftengine.bukkit.item.BukkitItemManager", true, loader);
            var itemType = Class.forName("net.momirealms.craftengine.core.item.Item", true, loader);
            var empty = Class.forName("net.momirealms.craftengine.core.item.ItemBuildContext", true, loader).getMethod("empty").invoke(null);
            var manager = managerType.getMethod("instance").invoke(null);
            var wrapped = managerType.getMethod("wrap", Object.class).invoke(manager,
                    org.bukkit.craftbukkit.inventory.CraftItemStack.asNMSCopy(old));
            var result = managerType.getMethod("updateItem", itemType, java.util.function.Supplier.class)
                    .invoke(manager, wrapped, (java.util.function.Supplier<Object>) () -> empty);
            var item = result.getClass().getMethod("finalItem").invoke(result);
            return org.bukkit.craftbukkit.inventory.CraftItemStack.asBukkitCopy(
                    (net.minecraft.world.item.ItemStack) itemType.getMethod("minecraftItem").invoke(item));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("CraftEngine 아이템 갱신 실패", e);
        }
    }

    static boolean registered(String id) {
        return CraftEngineItems.byId(id) != null;
    }

    void give(Bot bot, String id, int amount) {
        run(() -> {
            int left = amount;
            while (left > 0) {
                int n = Math.min(left, 64);
                bot.player().getInventory().addItem(item(id, n));
                left -= n;
            }
        });
    }

    int count(Bot bot, String id) {
        return main(() -> count(bot.player(), id));
    }

    static int count(Player player, String id) {
        int total = 0;
        for (var stack : player.getInventory().getStorageContents()) {
            if (stack != null && !stack.isEmpty()) {
                if (is(stack, id)) {
                    total += stack.getAmount();
                }
            }
        }
        return total;
    }

    static boolean is(ItemStack stack, String id) {
        var key = CraftEngineItems.getCustomItemId(stack);
        return key != null && key.toString().equals(id);
    }

    void clearInventory(Bot bot) {
        run(() -> bot.player().getInventory().clear());
    }

    // ---------- DB·Docker ----------

    Connection core() throws SQLException {
        return DriverManager.getConnection(cfg.getProperty("core.url"), cfg.getProperty("core.user"),
                cfg.getProperty("core.password"));
    }

    Connection eco() throws SQLException {
        var url = cfg.getProperty("eco.url");
        return url.startsWith("jdbc:sqlite:") ? DriverManager.getConnection(url)
                : DriverManager.getConnection(url, cfg.getProperty("eco.user"), cfg.getProperty("eco.password"));
    }

    static long scalar(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : -1;
            }
        }
    }

    static String text(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    static int update(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement.executeUpdate();
        }
    }

    /** Core DB 소수 값 하나. 행이 없으면 NaN. */
    double coreScalarDouble(String sql, Object... args) {
        try (var c = core(); var statement = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getDouble(1) : Double.NaN;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    long coreScalar(String sql, Object... args) {
        try (var c = core()) {
            return scalar(c, sql, args);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@code docker stop|start|pause|unpause} (격리 컨테이너 이름만 허용). 결과 종료 코드가 0이 아니면 예외.
     * pause는 연결을 끊지 않고 응답만 멈춘다 (진행 중인 쿼리가 대기). 실행기는 다음 단계 전에 unpause한다.
     */
    void docker(String action, String containerKey) {
        var name = cfg.getProperty(containerKey, "");
        if (!name.startsWith("shk-rt-") || !List.of("stop", "start", "pause", "unpause").contains(action)) {
            throw new IllegalStateException("허용되지 않은 docker 작업: " + action + " " + name);
        }
        try {
            var process = new ProcessBuilder("docker", action, name).redirectErrorStream(true).start();
            var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(120, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IllegalStateException("docker " + action + " 실패: " + output);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        if (action.equals("start")) {
            waitForDatabase(containerKey.startsWith("core") ? "core" : "eco");
        }
    }

    private void waitForDatabase(String which) {
        long end = System.currentTimeMillis() + 90_000;
        while (System.currentTimeMillis() < end) {
            try (var c = which.equals("core") ? core() : eco()) {
                scalar(c, "SELECT 1");
                return;
            } catch (SQLException e) {
                sleep(1000);
            }
        }
        throw new IllegalStateException(which + " DB가 다시 열리지 않음");
    }

    // ---------- 결과 ----------

    void record(String id, String refs, Status status, String detail) {
        var row = new LinkedHashMap<String, Object>();
        row.put("phase", phase);
        row.put("id", id);
        row.put("refs", refs);
        row.put("status", status.name());
        row.put("detail", detail);
        row.put("at", Instant.now().toString());
        synchronized (results) {
            results.add(row);
        }
        plugin.getLogger().info("[RT] " + status + " " + id + " (" + refs + ") " + detail);
    }

    boolean check(String id, String refs, boolean ok, String detail) {
        record(id, refs, ok ? Status.PASS : Status.FAIL, detail);
        return ok;
    }

    /** 시나리오 하나를 실행한다. 예외는 실패로 기록하고 다음 시나리오로 넘어간다. */
    void scenario(String id, String refs, Scenario body) {
        try {
            body.run();
        } catch (Throwable error) {
            var trace = new java.io.StringWriter();
            error.printStackTrace(new java.io.PrintWriter(trace));
            record(id, refs, Status.FAIL, "예외: " + error + " | " + firstLines(trace.toString(), 6)
                    + " | 원인: " + firstLines(cause(error), 8));
        }
    }

    @FunctionalInterface
    interface Scenario {
        void run() throws Exception;
    }

    /** 가장 안쪽 원인과 그 호출 위치. 명령 실행 예외는 겉만 보면 이유를 알 수 없다. */
    private static String cause(Throwable error) {
        var root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        var trace = new java.io.StringWriter();
        root.printStackTrace(new java.io.PrintWriter(trace));
        return trace.toString();
    }

    private static String firstLines(String text, int lines) {
        return String.join(" / ", text.lines().limit(lines).toList());
    }

    void write(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        var json = new StringBuilder("[\n");
        synchronized (results) {
            for (int i = 0; i < results.size(); i++) {
                json.append("  ").append(Json.object(results.get(i))).append(i + 1 < results.size() ? ",\n" : "\n");
            }
        }
        json.append("]\n");
        Files.writeString(file, json, StandardCharsets.UTF_8);
    }
}
