package kr.shkworld.shktown.runtimetests;

import com.xiaoyiluck.meoweco.api.MeowEcoAPI;
import kr.shkworld.shktown.runtimetests.Ctx.Status;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * S9 H2: 비동기 영수증 출금(서로 다른 reference)과 메인 스레드 Vault 입출금이 같은 계정에서 겹칠 때 잔액이 맞는가.
 * Core 승급은 비동기 스레드에서 {@code MeowEcoAPI.debitWithReceipt}를, 상점(UltimateShop Vault 훅)·납품·교환·도구 구매는
 * 메인 스레드에서 Classic Vault({@code net.milkbowl.vault.economy.Economy})를 쓴다. 이 단계는 그 두 경로를 그대로 쓴다.
 *
 * <ul>
 *   <li>{@code H2-race-N} (판정): 출금 스레드마다 출금 사이에 짧게 쉬어 메인 스레드가 계속 틱을 돌게 한 채, 같은 계정에 Vault
 *       입출금을 섞는다. 최종 잔액 = 시작 − DEBITED 영수증 수 × 출금액 + 입금 성공 합 − 출금 성공 합, 출금 true 수 =
 *       DEBITED 영수증 수, 겹친 틱 ≥ {@link #MIN_OVERLAP_TICKS}.</li>
 *   <li>{@code H2-burst-same|other} (측정): 쉬지 않는 연속 출금 동안 메인 스레드가 실행한 틱 수. same은 같은 계정, other는
 *       다른 계정에 Vault 거래를 한다 (MeowEco 내부 대기의 범위 확인). 잔액 대조도 함께 기록한다.</li>
 * </ul>
 */
final class EconRace {
    private EconRace() {}

    static final String REFS = "S9 H2, ECONOMY-AC-006";
    static final String BOT = "s8_race";
    static final String OTHER_BOT = "s8_race_other";
    static final String CURRENCY = "money";
    static final int ROUNDS = 5;
    static final int THREADS = 4;
    static final long DURATION_MILLIS = 3_000;
    /** 판정 라운드에서 출금 스레드가 출금 사이에 쉬는 시간. 실제 승급은 드물게 한 번씩 출금한다. */
    static final long PAUSE_MILLIS = 5;
    static final int MIN_OVERLAP_TICKS = 20;
    static final int VAULT_OPS_PER_TICK = 20;
    static final double DEBIT = 1.0;
    static final double DEPOSIT = 3.0;
    static final double WITHDRAW = 2.0;
    static final double START = 1_000_000.0;
    static final double EPSILON = 1e-6;

    record Outcome(double expectedDebitAccount, double endDebitAccount, double expectedVaultAccount,
                   double endVaultAccount, int debitedTrue, int debitedReceipts, int references,
                   TreeMap<String, Integer> states, int deposits, int withdraws, int vaultFailures, int overlapTicks,
                   long millis, boolean finished, String errors, String stored) {
        boolean balanced() {
            return finished && errors.equals("[]") && debitedTrue == debitedReceipts && debitedReceipts == references
                    && Math.abs(endDebitAccount - expectedDebitAccount) < EPSILON
                    && Math.abs(endVaultAccount - expectedVaultAccount) < EPSILON;
        }

        String detail() {
            return "출금 계정 끝=" + endDebitAccount + " 기대=" + expectedDebitAccount
                    + " | Vault 계정 끝=" + endVaultAccount + " 기대=" + expectedVaultAccount
                    + " | 영수증 출금 true=" + debitedTrue + " 영수증 상태=" + states
                    + " | Vault 입금 성공=" + deposits + " 출금 성공=" + withdraws + " 실패=" + vaultFailures
                    + " | 겹친 틱=" + overlapTicks + " 경과=" + millis + "ms 완료=" + finished + " 예외=" + errors
                    + " | 저장소 행(참고)=" + stored;
        }
    }

    static String run(Ctx c) throws Exception {
        var bot = c.join(BOT);
        var other = c.join(OTHER_BOT);
        for (int round = 1; round <= ROUNDS; round++) {
            String id = "H2-race-" + round;
            c.scenario(id, REFS, () -> {
                var outcome = race(c, bot, bot, PAUSE_MILLIS, id);
                // 잔액 불일치는 실패. 잔액은 맞지만 메인 스레드가 거의 돌지 못해 겹침이 적으면 근거가 약하므로 미검증.
                // (MeowEco MySQL은 출금 중 메인 스레드를 멈춘다: ECONOMY-RISK-018, S9 실행 기록)
                var status = !outcome.balanced() ? Status.FAIL
                        : outcome.overlapTicks() >= MIN_OVERLAP_TICKS ? Status.PASS : Status.UNVERIFIED;
                c.record(id, REFS, status, outcome.detail());
            });
        }
        for (var target : new Bot[]{bot, other}) {
            String id = "H2-burst-" + (target == bot ? "same" : "other");
            c.scenario(id, REFS, () -> {
                var outcome = race(c, bot, target, 0, id);
                // 측정: 잔액 불일치만 실패로 보고, 틱 수는 기록만 한다.
                c.record(id, REFS + " (측정: 연속 출금 중 메인 스레드 틱)",
                        outcome.balanced() ? Status.UNVERIFIED : Status.FAIL,
                        "잔액 일치=" + outcome.balanced() + " | " + outcome.detail());
            });
        }
        // 재시작 후 대조: 마지막 잔액이 저장소에 그대로 남는가.
        var expect = new Properties();
        expect.setProperty("expected", Double.toString(c.balance(bot)));
        try (Writer out = Files.newBufferedWriter(expectFile(c), StandardCharsets.UTF_8)) {
            expect.store(out, "S9 H2 expected balance");
        }
        return "stop";
    }
    /**
     * 출금 계정에 비동기 영수증 출금, Vault 계정에 메인 스레드 Vault 입출금을 동시에 한다.
     *
     * @param pauseMillis 출금 스레드가 출금 사이에 쉬는 시간 (0이면 연속)
     */
    private static Outcome race(Ctx c, Bot debitBot, Bot vaultBot, long pauseMillis, String name) throws Exception {
        c.setBalance(debitBot, START);
        if (vaultBot != debitBot) {
            c.setBalance(vaultBot, START);
        }
        c.ticks(5);
        double debitStart = c.balance(debitBot);
        double vaultStart = c.balance(vaultBot);

        var deposits = new AtomicInteger();
        var withdraws = new AtomicInteger();
        var vaultFailures = new AtomicInteger();
        var references = new ConcurrentLinkedQueue<String>();
        var debitedTrue = new AtomicInteger();
        var errors = new ConcurrentLinkedQueue<String>();
        var debiting = new AtomicBoolean();
        var overlapTicks = new AtomicInteger();

        // 메인 스레드: 매 틱 Classic Vault 입금·출금 (UltimateShop Vault 훅·납품·교환과 같은 API)
        var task = c.main(() -> Bukkit.getScheduler().runTaskTimer(c.plugin, () -> {
            var economy = Bukkit.getServicesManager().load(Economy.class);
            var player = vaultBot.player();
            if (debiting.get()) {
                overlapTicks.incrementAndGet();
            }
            for (int i = 0; i < VAULT_OPS_PER_TICK; i++) {
                if (economy.depositPlayer(player, DEPOSIT).transactionSuccess()) {
                    deposits.incrementAndGet();
                } else {
                    vaultFailures.incrementAndGet();
                }
                if (economy.withdrawPlayer(player, WITHDRAW).transactionSuccess()) {
                    withdraws.incrementAndGet();
                } else {
                    vaultFailures.incrementAndGet();
                }
            }
        }, 1L, 1L));

        // 비동기 스레드: 서로 다른 reference로 영수증 출금 (승급 ①과 같은 API)
        var ready = new CountDownLatch(1);
        var done = new CountDownLatch(THREADS);
        for (int t = 0; t < THREADS; t++) {
            var thread = new Thread(() -> {
                try {
                    ready.await();
                    long deadline = System.currentTimeMillis() + DURATION_MILLIS;
                    while (System.currentTimeMillis() < deadline) {
                        var reference = UUID.randomUUID().toString();
                        references.add(reference);
                        try {
                            if (MeowEcoAPI.get().debitWithReceipt(debitBot.id, CURRENCY, DEBIT, reference, false)) {
                                debitedTrue.incrementAndGet();
                            }
                        } catch (RuntimeException e) {
                            errors.add(e.toString());
                        }
                        if (pauseMillis > 0) {
                            Thread.sleep(pauseMillis);
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }, "S8Race-" + name + "-" + t);
            thread.setDaemon(true);
            thread.start();
        }
        long began = System.nanoTime();
        debiting.set(true);
        ready.countDown();
        boolean finished = done.await(120, TimeUnit.SECONDS);
        long millis = (System.nanoTime() - began) / 1_000_000;
        debiting.set(false);
        c.run(task::cancel);
        c.ticks(10);

        double debitEnd = c.balance(debitBot);
        double vaultEnd = c.balance(vaultBot);
        int debitedReceipts = 0;
        var states = new TreeMap<String, Integer>();
        for (var reference : references) {
            var state = MeowEcoAPI.get().getReceiptState(debitBot.id, CURRENCY, reference);
            states.merge(String.valueOf(state), 1, Integer::sum);
            if ("DEBITED".equals(state)) {
                debitedReceipts++;
            }
        }
        double vaultDelta = deposits.get() * DEPOSIT - withdraws.get() * WITHDRAW;
        double debitExpected = debitStart - debitedReceipts * DEBIT + (vaultBot == debitBot ? vaultDelta : 0);
        double vaultExpected = vaultBot == debitBot ? debitExpected : vaultStart + vaultDelta;
        return new Outcome(debitExpected, debitEnd, vaultExpected, vaultEnd, debitedTrue.get(), debitedReceipts,
                references.size(), states, deposits.get(), withdraws.get(), vaultFailures.get(), overlapTicks.get(),
                millis, finished, errors.toString(), storedBalance(c, debitBot.id));
    }

    static String after(Ctx c) throws Exception {
        var expect = new Properties();
        try (Reader in = Files.newBufferedReader(expectFile(c), StandardCharsets.UTF_8)) {
            expect.load(in);
        }
        double expected = Double.parseDouble(expect.getProperty("expected"));
        var bot = c.join(BOT);
        c.ticks(10);
        double balance = c.balance(bot);
        c.check("H2-race-after-restart", REFS, !Double.isNaN(expected) && Math.abs(balance - expected) < EPSILON,
                "재시작 후 잔액=" + balance + " 기대(재시작 전 마지막 잔액)=" + expected
                        + " 저장소 행=" + storedBalance(c, bot.id));
        return "stop";
    }

    /** MeowEco 저장소의 계정 행 (참고용: 캐시와 저장 시점이 다를 수 있음). */
    private static String storedBalance(Ctx c, UUID id) {
        try (var db = c.eco(); var statement = db.prepareStatement(
                "SELECT balance, frozen_balance FROM meoweco_accounts WHERE uuid = ? AND currency = ?")) {
            statement.setString(1, id.toString());
            statement.setString(2, CURRENCY);
            try (var rows = statement.executeQuery()) {
                var out = new ArrayList<String>();
                while (rows.next()) {
                    out.add("balance=" + rows.getDouble(1) + " frozen=" + rows.getDouble(2));
                }
                return out.toString();
            }
        } catch (Exception e) {
            return "조회 실패 " + e;
        }
    }

    private static Path expectFile(Ctx c) throws IOException {
        var dir = c.plugin.getDataFolder().toPath();
        Files.createDirectories(dir);
        return dir.resolve("econ-race.properties");
    }
}
