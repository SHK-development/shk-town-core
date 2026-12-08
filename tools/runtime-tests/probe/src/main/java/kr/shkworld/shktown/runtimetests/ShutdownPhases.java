package kr.shkworld.shktown.runtimetests;

import com.xiaoyiluck.meoweco.api.MeowEcoAPI;
import kr.shkworld.shktown.runtimetests.Ctx.Status;
import org.bukkit.Bukkit;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static kr.shkworld.shktown.runtimetests.Phases.ADMIN_NAME;
import static kr.shkworld.shktown.runtimetests.Phases.ADMIN_PERMS;
import static kr.shkworld.shktown.runtimetests.Phases.MINING;
import static kr.shkworld.shktown.runtimetests.Phases.T;

/**
 * S9 H1 안전 종료 (operations.md). 단계가 {@code /shkstop}을 부르고 "drain"으로 끝나면 프로브는 서버를 끄지 않고
 * Core의 안전 종료가 서버를 끈다. 결과는 종료 전에 미리 쓴다.
 * <ul>
 *   <li>{@code shutdown-drain}: 승급 ③ 기록을 Core DB pause로 붙잡은 채 {@code /shkstop}. 드레인 중 신규 명령·상점
 *       거래·접속 거부, 서버가 기다림. pause를 풀면 ③이 끝나고 서버가 스스로 종료.
 *       {@code after-shutdown-drain}: 거래 확정, 종료 기록 없음.</li>
 *   <li>{@code shutdown-timeout-b}: ② 재료 차감 후 ③을 붙잡은 채 마감 초과 → 종료 기록.
 *       {@code after-…}: {@code SHUTDOWN_AFTER_MATERIALS} 보류, 재료 0, 관리자 승급 확정.</li>
 *   <li>{@code shutdown-timeout-a} (MeowEco MySQL만): MeowEco DB pause로 ① 출금이 끝나지 않은 채 마감 초과.
 *       {@code after-…}: {@code SHUTDOWN_BEFORE_MATERIALS} 보류, 재료 그대로.</li>
 *   <li>{@code badjob}: 잘못된 {@code mining.yml}(실행기가 씀)로 기동 → 벌목은 동작, 채광만 꺼짐 (S9 M2).</li>
 * </ul>
 */
final class ShutdownPhases {
    private ShutdownPhases() {}

    static final String REFS = "S9 H1·D1 (OPERATIONS 안전 종료), ECONOMY-DEC-013";
    static final String REFUSAL = "서버 종료를 준비 중";

    static String run(Ctx c) throws Exception {
        return switch (c.phase) {
            case "shutdown-drain" -> drain(c);
            case "after-shutdown-drain" -> afterDrain(c);
            case "shutdown-timeout-b" -> timeoutB(c);
            case "after-shutdown-timeout-b" -> afterTimeoutB(c);
            case "shutdown-timeout-a" -> timeoutA(c);
            case "after-shutdown-timeout-a" -> afterTimeoutA(c);
            case "badjob" -> badJob(c);
            default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
        };
    }

    // ---------- shutdown-drain ----------

    static String drain(Ctx c) throws Exception {
        var p = promotionPlayer(c, "s8_drain_");
        var other = c.join("s8_drain_other");
        c.clearInventory(other);
        c.setBalance(other, 100);
        var tx = stallBeforeRecord(c, p);
        if (tx == null) {
            c.record("S9-drain-setup", REFS, Status.FAIL, "승급 ② 이후 ③ 대기 상태를 만들지 못함");
            c.docker("unpause", "core.container");
            return "stop";
        }
        c.console("shkstop S8 안전 종료 검증");
        c.ticks(5);

        var command = c.command(other, "채광", REFUSAL, 5_000);
        var shop = c.main(() -> Shop.buy(other.player()));
        c.ticks(2);
        int stones = c.main(() -> Shop.stones(other.player()));
        double balance = c.balance(other);
        var login = new AsyncPlayerPreLoginEvent("s8_late", InetAddress.getLoopbackAddress(), UUID.randomUUID());
        login.callEvent();
        c.check("S9-drain-refuse", REFS, Ctx.has(command, REFUSAL) && stones == 0 && balance == 100
                        && login.getLoginResult() == AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                "명령=" + command + " 상점=" + shop + " 돌=" + stones + " 잔액=" + balance + " 접속=" + login.getLoginResult());

        Ctx.sleep(3_000);
        boolean waiting = c.main(() -> !Bukkit.isStopping());
        c.check("S9-drain-waits", REFS, waiting, "③ 기록이 Core DB pause로 대기 중인 3초 뒤에도 서버가 종료되지 않음=" + waiting);

        saveExpect(c, "drain", tx, p.player().getName());
        flush(c);
        // ③이 끝나면 안전 종료가 서버를 끈다 (이 스레드는 결과를 이미 썼다).
        c.docker("unpause", "core.container");
        return "drain";
    }

    static String afterDrain(Ctx c) throws Exception {
        var expect = loadExpect(c, "drain");
        var tx = expect.getProperty("tx");
        var p = c.join(expect.getProperty("bot"));
        c.ticks(140); // 종료 기록 반영(시작 100틱 뒤)을 지나서 확인
        var state = Phases.txState(c, tx);
        int grade = Phases.grade(c, p, "mining");
        int coal = c.count(p, MINING.m1());
        double balance = c.balance(p);
        long records = ledgerFiles(c);
        long shutdownEvents = shutdownEvents(c, tx);
        c.check("S9-drain-after-restart", REFS, "CONFIRMED".equals(state) && grade == 8 && coal == 0
                        && balance == 10_000 && records == 0 && shutdownEvents == 0,
                "상태=" + state + " 등급=" + grade + " 석탄=" + coal + " 잔액=" + balance + " 종료 기록 파일=" + records
                        + " SHUTDOWN_RECORD=" + shutdownEvents);
        return "stop";
    }

    // ---------- shutdown-timeout-b ----------

    static String timeoutB(Ctx c) throws Exception {
        var p = promotionPlayer(c, "s8_tob_");
        var tx = stallBeforeRecord(c, p);
        if (tx == null) {
            c.record("S9-timeout-b", REFS, Status.FAIL, "승급 ② 이후 ③ 대기 상태를 만들지 못함");
            c.docker("unpause", "core.container");
            return "stop";
        }
        c.console("shkstop S8 시간 초과 검증 (재료 차감 후)");
        c.record("S9-timeout-b", REFS, Status.PASS, "재료 차감·저장 후 ③ 대기(Core DB pause) 중 /shkstop, 마감 초과 종료 예정. tx=" + tx);
        saveExpect(c, "timeout-b", tx, p.player().getName());
        flush(c);
        return "drain"; // Core DB는 pause 상태로 두고 끝낸다. 실행기가 다음 단계 전에 unpause한다.
    }

    static String afterTimeoutB(Ctx c) throws Exception {
        var expect = loadExpect(c, "timeout-b");
        var tx = expect.getProperty("tx");
        var p = c.join(expect.getProperty("bot"));
        var admin = c.join(ADMIN_NAME, ADMIN_PERMS);
        c.await(() -> Phases.holdReason(c, tx) != null || !"INTENT".equals(Phases.txState(c, tx)), 60_000);
        var hold = Phases.holdReason(c, tx);
        int grade = Phases.grade(c, p, "mining");
        int coal = c.count(p, MINING.m1());
        double balance = c.balance(p);
        long records = ledgerFiles(c);
        var inspect = c.command(admin, "shktx inspect " + tx, "현재 영수증", T);
        c.check("S9-timeout-b-after-restart", REFS, "SHUTDOWN_AFTER_MATERIALS".equals(hold) && grade == 9 && coal == 0
                        && balance == 10_000 && records == 0 && Ctx.has(inspect, "SHUTDOWN_RECORD"),
                "보류=" + hold + " 등급=" + grade + " 석탄=" + coal + " 잔액=" + balance + " 종료 기록 파일=" + records
                        + " inspect=" + inspect);
        var promote = c.command(admin, "shktx promote " + tx + " materials_settled S8 종료 기록상 재료 차감 확인", "완료", T);
        c.check("S9-timeout-b-recovery", REFS, Ctx.has(promote, "CONFIRMED") && Phases.grade(c, p, "mining") == 8
                        && c.balance(p) == 10_000,
                "확정=" + promote + " 등급=" + Phases.grade(c, p, "mining") + " 잔액=" + c.balance(p) + " (추가 출금 없음)");
        return "stop";
    }

    // ---------- shutdown-timeout-a (MeowEco MySQL) ----------

    static String timeoutA(Ctx c) throws Exception {
        if (c.cfg.getProperty("eco.url", "").startsWith("jdbc:sqlite:")) {
            c.record("S9-timeout-a", REFS, Status.OUT_OF_SCOPE, "MeowEco SQLite에서는 출금을 멈출 수 없음 (MySQL 실행에서 확인)");
            return "stop";
        }
        var p = promotionPlayer(c, "s8_toa_");
        c.docker("pause", "eco.container");
        c.run(() -> p.player().performCommand("채광승급"));
        String tx = null;
        long end = System.currentTimeMillis() + T;
        while (tx == null && System.currentTimeMillis() < end) {
            tx = Phases.intentTx(c, p);
            Ctx.sleep(50);
        }
        if (tx == null) {
            c.record("S9-timeout-a", REFS, Status.FAIL, "INTENT를 관측하지 못함");
            c.docker("unpause", "eco.container");
            return "stop";
        }
        Ctx.sleep(1_000);
        c.console("shkstop S8 시간 초과 검증 (출금 중)");
        c.record("S9-timeout-a", REFS, Status.PASS, "MeowEco DB pause로 ① 출금이 끝나지 않은 채 /shkstop, 마감 초과 종료 예정. tx=" + tx);
        saveExpect(c, "timeout-a", tx, p.player().getName());
        flush(c);
        return "drain";
    }

    static String afterTimeoutA(Ctx c) throws Exception {
        if (c.cfg.getProperty("eco.url", "").startsWith("jdbc:sqlite:")) {
            c.record("S9-timeout-a-after-restart", REFS, Status.OUT_OF_SCOPE, "MeowEco SQLite");
            return "stop";
        }
        var expect = loadExpect(c, "timeout-a");
        var tx = expect.getProperty("tx");
        var p = c.join(expect.getProperty("bot"));
        c.await(() -> Phases.holdReason(c, tx) != null || !"INTENT".equals(Phases.txState(c, tx)), 60_000);
        var hold = Phases.holdReason(c, tx);
        int grade = Phases.grade(c, p, "mining");
        int coal = c.count(p, MINING.m1());
        double balance = c.balance(p);
        var receipt = c.main(() -> String.valueOf(MeowEcoAPI.get().getReceiptState(p.id, "money", tx)));
        c.check("S9-timeout-a-after-restart", REFS, "SHUTDOWN_BEFORE_MATERIALS".equals(hold) && grade == 9 && coal == 20
                        && ledgerFiles(c) == 0,
                "보류=" + hold + " 등급=" + grade + " 석탄=" + coal + " 잔액=" + balance + " 영수증=" + receipt
                        + " (출금은 재시작 후 영수증으로 판단, 재료는 그대로)");
        return "stop";
    }

    // ---------- badjob (S9 M2) ----------

    static String badJob(Ctx c) throws Exception {
        var p = c.join("s8_badjob");
        var wood = c.commandAny(p, "벌목", T, "급 ·", "라이센스", "활성화되어 있지 않습니다", "처리하지 못했습니다");
        var mining = c.commandAny(p, "채광", T, "급 ·", "라이센스", "활성화되어 있지 않습니다", "처리하지 못했습니다");
        c.check("S9-M2-job-isolation", "S9 M2, RESOURCE-NODE (직업별 초기화 격리)",
                !Ctx.has(wood, "활성화되어 있지 않습니다") && Ctx.has(mining, "활성화되어 있지 않습니다"),
                "잘못된 mining.yml로 기동: 벌목=" + wood + " 채광=" + mining);
        return "stop";
    }

    // ---------- 공통 ----------

    static Bot promotionPlayer(Ctx c, String prefix) throws Exception {
        var name = prefix + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
        var p = c.join(name);
        c.console("shktown-tutorial-complete " + p.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ?", p.id.toString()) == 3, T);
        Phases.setGrade(c, p, "mining", 9, 2500);
        c.clearInventory(p);
        c.give(p, MINING.m1(), 20);
        c.setBalance(p, 60_000);
        c.run(() -> p.player().saveData());
        c.ticks(20);
        return p;
    }

    /**
     * 승급을 시작해 ② 재료 차감·저장까지 진행시키고, ③ 결과 기록은 Core DB pause로 붙잡는다. INTENT가 보이는 틱에 메인
     * 스레드를 잠시 붙잡아(promo-crash와 같은 방식) ①의 출금이 끝나고 Core DB를 멈춘 뒤 ②를 진행시킨다.
     *
     * @return 거래 ID, 실패하면 null (Core DB는 pause 상태일 수 있음)
     */
    static String stallBeforeRecord(Ctx c, Bot p) throws Exception {
        var release = new CountDownLatch(1);
        var caught = new AtomicReference<String>();
        var gate = new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void onTickStart(com.destroystokyo.paper.event.server.ServerTickStartEvent event) {
                if (caught.get() != null) {
                    return;
                }
                var found = Phases.intentTx(c, p);
                if (found == null) {
                    return;
                }
                caught.set(found);
                try {
                    release.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        c.run(() -> Bukkit.getPluginManager().registerEvents(gate, c.plugin));
        c.run(() -> p.player().performCommand("채광승급"));
        long end = System.currentTimeMillis() + T;
        while (caught.get() == null && System.currentTimeMillis() < end) {
            Ctx.sleep(20);
        }
        var tx = caught.get();
        if (tx == null) {
            release.countDown();
            return null;
        }
        Ctx.sleep(1_500); // ① 출금이 끝날 시간
        c.docker("pause", "core.container");
        release.countDown();
        boolean taken = c.await(() -> Ctx.count(p.player(), MINING.m1()) == 0, T);
        c.run(() -> org.bukkit.event.HandlerList.unregisterAll(gate));
        return taken ? tx : null;
    }

    static long ledgerFiles(Ctx c) throws IOException {
        var dir = c.plugin.getDataFolder().toPath().getParent().resolve("SHKTown").resolve("shutdown-records");
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".properties")).count();
        }
    }

    static long shutdownEvents(Ctx c, String tx) {
        return c.coreScalar("SELECT COUNT(*) FROM economy_transaction_events WHERE tx_id = ? AND event_type = 'SHUTDOWN_RECORD'", tx);
    }

    static void saveExpect(Ctx c, String name, String tx, String bot) throws IOException {
        var expect = new Properties();
        expect.setProperty("tx", tx);
        expect.setProperty("bot", bot);
        var out = new StringWriter();
        expect.store(out, "S9 expect");
        Files.writeString(c.plugin.getDataFolder().toPath().resolve("expect-shutdown-" + name + ".properties"),
                out.toString(), StandardCharsets.UTF_8);
    }

    static Properties loadExpect(Ctx c, String name) throws IOException {
        var expect = new Properties();
        try (Reader in = Files.newBufferedReader(c.plugin.getDataFolder().toPath()
                .resolve("expect-shutdown-" + name + ".properties"), StandardCharsets.UTF_8)) {
            expect.load(in);
        }
        return expect;
    }

    /** 안전 종료가 서버를 끄기 전에 결과를 써 둔다. */
    static void flush(Ctx c) throws IOException {
        c.write(c.plugin.getDataFolder().toPath().resolve("results").resolve(c.phase + ".json"));
    }
}
