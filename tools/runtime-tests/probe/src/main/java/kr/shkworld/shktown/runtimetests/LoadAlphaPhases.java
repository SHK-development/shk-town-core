package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import kr.shkworld.shktown.runtimetests.Ctx.Status;
import kr.shkworld.shktown.runtimetests.LoadPhases.Ledger;
import kr.shkworld.shktown.runtimetests.LoadPhases.TickMeter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 알파 직전 부하 측정 보강 (docs/RUNTIME_TESTS.md "알파 직전 부하 측정 설계", T-CORE-005, POL-076).
 * 기존 {@link LoadPhases}와 같은 방식(같은 틱 N명 실행, 잔액 대조, 영수증 대조)으로 아래 세 단계를 잰다.
 * 판정 기준(평균 MSPT ≤ 50ms, 최대 틱 ≤ 250ms)은 QA가 확정하며 여기서는 수치와 정합성만 기록한다.
 * 정합성(실패·중복·잔액 불일치 0)은 FAIL, 시간 수치는 결과 detail의 avgMspt·maxTick에 남긴다.
 * <ul>
 *   <li>{@code load-idle}: L-0 대기 기준선. N명이 접속만 한 채 {@code load.idle-minutes}(기본 5)분 두고 MSPT를 잰다.
 *       나중 단계와 비교하는 값이다. 서버 기동 때 로그에 남긴 SHKTown 활성화 시간(스키마 이전 포함)도 함께 기록한다.</li>
 *   <li>{@code load-transit}: 버스·기차·택시 요금을 N명이 같은 틱에 낸다 (실제 {@code /교통 이용} 경로).</li>
 *   <li>{@code load-service}: 수리비·일반 치료비·전당포 대리 감정(500원, 국고 300원)·시청 물품 주문을 같은 틱에 낸다.</li>
 * </ul>
 * 측정 구간: transit·service는 준비(이동·화면 열기)를 빼고 "같은 틱 실행 ~ 정산 대기 끝"만 평균에 넣는다. 준비가 섞이면 평균이
 * 희석되기 때문이다. 정산 대조는 거래 유형별 확정 영수증(economy_transactions) 수와 잔액·국고 증감을 쓴다.
 * 콘텐츠 설정(pawnshop·cityhall.shop)은 실행기가 이 단계 시작 때 깔고, 교통 설정(transit.yml·locations.yml)은 이 클래스가
 * 단계 안에서 쓰고 끝나면 원래대로 돌린다.
 */
final class LoadAlphaPhases {
    private static final String REFS = "RUNTIME_TESTS 알파 직전 부하 측정, T-CORE-005, POL-076";
    private static final Pattern BOOT = Pattern.compile("기동 소요 (\\d+)ms");

    private static final String TX_TRANSIT = "TRANSIT_FARE";
    private static final String TX_REPAIR = "REPAIR_FEE";
    private static final String TX_PAWN = "PAWN_APPRAISAL";
    private static final String TX_TREATMENT = "MEDICAL_TREATMENT";

    /** repair.yml 수리 스테이션 요금: 내구도 34~66%(노랑). 다이아 곡괭이 피해 780/1561 = 남은 50%. */
    private static final long REPAIR_FEE = 2_500;
    private static final int REPAIR_DAMAGE = 780;
    private static final int REPAIR_CONFIRM_OK = 15;
    private static final long PAWN_FEE = 500;
    private static final long PAWN_TREASURY_SHARE = 300;
    private static final int PAWN_SLOT_APPRAISE = 14;
    private static final int PAWN_SLOT_START = 16;
    private static final String MAGNIFIER = "shktown:crafting_magnifier";
    private static final String PAWN_TARGET = "shktown:theft_vinyl_bag";
    /** health 30%는 medical.yml 기준(50%) 미만이라 low 요금(10,000, 구급대원 몫 2,000, 국고 8,000). */
    private static final long TREATMENT_FEE = 10_000;
    private static final long TREATMENT_MEDIC_SHARE = 2_000;
    private static final String SYRINGE = "shktown:medical_syringe_119";
    private static final String ORDER_PRODUCT = "이동권";
    private static final int ORDER_QUANTITY = 2;

    private LoadAlphaPhases() {}

    static String run(Ctx c) throws Exception {
        int rounds = Integer.parseInt(c.cfg.getProperty("load.rounds", "5").trim());
        long idleMinutes = Long.parseLong(c.cfg.getProperty("load.idle-minutes", "5").trim());
        if (c.phase.equals("load-idle")) {
            bootTime(c);
        }
        for (var token : c.cfg.getProperty("load.players", "10").split(",")) {
            int n = Integer.parseInt(token.trim());
            switch (c.phase) {
                case "load-idle" -> idle(c, n, idleMinutes);
                case "load-transit" -> transit(c, n, rounds);
                case "load-service" -> service(c, n, rounds);
                default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
            }
        }
        return "stop";
    }

    // ---------- 기동 시간 ----------

    /**
     * SHKTown 활성화 시간(스키마 이전 포함)을 서버 로그의 "기동 소요 N ms" 줄에서 읽는다. 이 줄은 SHKTown.onEnable이 남기며
     * 이 커밋 이후의 플러그인에만 있다. 없으면 측정하지 못한 것이다(UNVERIFIED).
     */
    static void bootTime(Ctx c) {
        var matcher = BOOT.matcher(c.serverLog());
        long last = -1;
        while (matcher.find()) {
            last = Long.parseLong(matcher.group(1));
        }
        if (last < 0) {
            c.record("L-0-boot-time", REFS, Status.UNVERIFIED,
                    "서버 로그에 '기동 소요 N ms' 줄이 없다: 이 줄을 남기는 플러그인 빌드가 아니다");
        } else {
            c.check("L-0-boot-time", REFS, true, "SHKTown 활성화 소요 " + last + "ms (스키마 이전 포함, 로그의 마지막 기동)");
        }
    }

    // ---------- L-0 대기 기준선 ----------

    private static void idle(Ctx c, int n, long minutes) {
        var bots = LoadPhases.prepare(c, n);
        c.scenario("L-0-idle-" + n, REFS, () -> {
            // 접속 직후 청크·초기화 작업이 가라앉도록 잠시 둔 뒤 잰다
            c.sleep(10_000);
            long heapBefore = heapMegabytes();
            var meter = TickMeter.start(c);
            long started = System.nanoTime();
            // 실행기의 무진행 감시(-StallMinutes)가 프로브 로그 줄만 진행으로 보므로 1분마다 한 줄 남긴다
            for (long minute = 1; minute <= minutes; minute++) {
                Ctx.sleep(60_000);
                c.plugin.getLogger().info("[RT] L-0-idle-" + n + " 대기 " + minute + "/" + minutes + "분");
            }
            long millis = (System.nanoTime() - started) / 1_000_000;
            String ticks = meter.stop(c);
            int online = c.main(() -> (int) bots.stream().filter(Bot::online).count());
            c.check("L-0-idle-" + n, REFS, online == n,
                    String.format(Locale.ROOT, "%d명 접속만 유지 %d분(%dms), 끝까지 접속 %d/%d, %s, 힙 %dMB → %dMB", n, minutes, millis,
                            online, n, ticks, heapBefore, heapMegabytes()));
        });
        quitAll(c, bots);
    }

    private static long heapMegabytes() {
        var runtime = Runtime.getRuntime();
        return (runtime.totalMemory() - runtime.freeMemory()) >> 20;
    }

    // ---------- 교통 요금 (버스·기차·택시) ----------

    private record Stop(String id, double x, double y, double z) {
        Location at(World world) {
            return new Location(world, x, y, z);
        }
    }

    private static void transit(Ctx c, int n, int rounds) throws Exception {
        var plugin = Bukkit.getPluginManager().getPlugin("SHKTown");
        Path dir = plugin.getDataFolder().toPath();
        Path locationsFile = dir.resolve("locations.yml");
        Path transitFile = dir.resolve("transit.yml");
        if (!Files.exists(transitFile) || !Files.exists(locationsFile)) {
            c.record("L-1-transit-" + n, REFS, Status.FAIL, "transit.yml 또는 locations.yml이 플러그인 폴더에 없다: " + dir);
            return;
        }
        byte[] locationsOriginal = Files.readAllBytes(locationsFile);
        byte[] transitOriginal = Files.readAllBytes(transitFile);
        var bots = new ArrayList<Bot>();
        try {
            var world = c.main(() -> Bukkit.getWorlds().getFirst());
            // 정류장 사이는 50~100블록: 반경 6 안에는 한 곳만 있게 한다
            var busA = stop(c, world, "ld_bus_a", 200.5, 200.5);
            var busB = stop(c, world, "ld_bus_b", 250.5, 200.5);
            var trainA = stop(c, world, "ld_train_a", 200.5, 260.5);
            var trainB = stop(c, world, "ld_train_b", 250.5, 260.5);
            var taxiA = stop(c, world, "ld_taxi_a", 200.5, 320.5);
            var taxiB = stop(c, world, "ld_taxi_b", 300.5, 320.5);
            writeTransit(locationsFile, transitFile, world.getName(), List.of(busA, busB, trainA, trainB, taxiA, taxiB));
            c.console("shktransit reload 부하 측정 교통 설정");
            c.ticks(20);
            bots.addAll(LoadPhases.prepare(c, n));
            ride(c, n, rounds, bots, world, "bus", busA, busB, 500);
            ride(c, n, rounds, bots, world, "train", trainA, trainB, 500);
            ride(c, n, rounds, bots, world, "taxi", taxiA, taxiB, -1);
        } finally {
            Files.write(locationsFile, locationsOriginal);
            Files.write(transitFile, transitOriginal);
            c.console("shktransit reload 부하 측정 교통 설정 복원");
            c.ticks(20);
            quitAll(c, bots);
        }
    }

    private static Stop stop(Ctx c, World world, String id, double x, double z) {
        int y = c.main(() -> world.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1);
        return new Stop(id, x, y, z);
    }

    /** 기본 파일의 다른 설정은 그대로 두고 지점·노선·역·승강장만 채운다. 원본은 호출한 쪽이 되돌린다. */
    private static void writeTransit(Path locationsFile, Path transitFile, String world, List<Stop> stops) throws IOException {
        var locations = YamlConfiguration.loadConfiguration(locationsFile.toFile());
        for (var stop : stops) {
            var point = new LinkedHashMap<String, Object>();
            point.put("world", world);
            point.put("x", stop.x());
            point.put("y", stop.y());
            point.put("z", stop.z());
            locations.set("points." + stop.id(), point);
        }
        locations.save(locationsFile.toFile());
        var transit = YamlConfiguration.loadConfiguration(transitFile.toFile());
        var route = new LinkedHashMap<String, Object>();
        route.put("id", "ldbus");
        route.put("name", "load bus");
        route.put("stops", List.of("ld_bus_a", "ld_bus_b"));
        transit.set("bus.routes", List.of(route));
        transit.set("train.stations", List.of("ld_train_a", "ld_train_b"));
        transit.set("taxi.cooldown-seconds", 0);
        transit.set("taxi.stands", List.of("ld_taxi_a", "ld_taxi_b"));
        transit.save(transitFile.toFile());
    }

    /**
     * 한 수단을 왕복하며 매 회 N명이 같은 틱에 {@code /교통 이용}을 한다. 요금은 {@code /교통 목록} 응답에서 읽어
     * 고정 요금(버스·기차)은 설정값과 같은지도 본다. 도착 못 한 봇과 확정 거래 수가 모자라거나 넘친 봇은 실패다.
     */
    private static void ride(Ctx c, int n, int rounds, List<Bot> bots, World world, String mode, Stop a, Stop b, long fixedFare) {
        String id = "L-1-transit-" + mode + "-" + n;
        c.scenario(id, REFS, () -> {
            var probe = bots.getFirst();
            place(c, probe, world, a, 0);
            c.ticks(10);
            var lines = c.commandAny(probe, "교통 목록", 5_000, "갈 수 있는 곳", "근처에서만");
            long fare = quotedFare(lines, b.id());
            if (fare <= 0) {
                c.check(id, REFS, false, "요금을 읽지 못했다(교통 설정을 읽지 못했거나 정류장 근처가 아니다) 응답=" + lines);
                return;
            }
            boolean fareOk = fixedFare < 0 || fare == fixedFare;
            for (var bot : bots) {
                c.setBalance(bot, 1_000_000);
            }
            var before = rowsBefore(c, bots, TX_TRANSIT);
            long totalBefore = total(c, TX_TRANSIT);
            var ledger = new Ledger();
            ledger.begin(c, bots);
            var meter = TickMeter.start(c);
            var burst = new Burst(meter);
            int arrivalFailures = 0;
            var sample = new ArrayList<String>();
            for (int round = 0; round < rounds; round++) {
                var from = round % 2 == 0 ? a : b;
                var to = round % 2 == 0 ? b : a;
                for (int i = 0; i < bots.size(); i++) {
                    place(c, bots.get(i), world, from, i);
                }
                c.ticks(10);
                c.run(() -> bots.forEach(Bot::take));
                burst.open();
                LoadPhases.sameTick(c, bots, "교통 이용 " + to.id());
                c.await(() -> bots.stream().allMatch(bot -> near(bot, world, to)), 30_000); // 버스는 다음에 설 때 타므로 최대 한 바퀴를 기다린다
                awaitTotal(c, TX_TRANSIT, totalBefore + (long) n * (round + 1), 10_000);
                c.ticks(30);
                burst.close();
                arrivalFailures += (int) c.main(() -> bots.stream().filter(bot -> !near(bot, world, to)).count()).longValue();
                if (round == 0) {
                    sample.addAll(c.main(bots.getFirst()::take));
                }
            }
            String ticks = meter.stop(c);
            var tally = tally(c, bots, before, TX_TRANSIT, rounds, -fare, ledger);
            var settled = ledger.settle(c, bots);
            c.check(id, REFS, settled.getKey() && tally.clean() && arrivalFailures == 0 && fareOk,
                    LoadPhases.summary(n, rounds, tally.failures(), burst.millis(), ticks, settled.getValue())
                            + ", 중복 " + tally.duplicates() + ", 확정 거래 " + tally.rows() + "/" + (long) n * rounds
                            + ", 도착 실패 " + arrivalFailures + ", 요금 " + fare + "원" + (fareOk ? "" : " (설정값 " + fixedFare + "과 다름)")
                            + ", 첫 봇 1회차 응답=" + sample);
        });
    }

    /** {@code /교통 목록} 줄 "- 이름 (id) 700원"에서 목적지 요금. 못 찾으면 -1. */
    private static long quotedFare(List<String> lines, String destination) {
        var pattern = Pattern.compile("\\(" + Pattern.quote(destination) + "\\)\\s*([0-9,]+)원");
        for (var line : lines) {
            var matcher = pattern.matcher(line);
            if (matcher.find()) {
                return Long.parseLong(matcher.group(1).replace(",", ""));
            }
        }
        return -1;
    }

    /** 정류장 반경(6) 안에 겹치지 않게 펼쳐 세운다. */
    private static void place(Ctx c, Bot bot, World world, Stop stop, int index) {
        c.run(() -> bot.player().teleport(new Location(world, stop.x() + (index % 8) * 0.5, stop.y(), stop.z() + (index / 8) * 0.5)));
    }

    private static boolean near(Bot bot, World world, Stop stop) {
        var at = bot.player().getLocation();
        return at.getWorld().equals(world) && Math.hypot(at.getX() - stop.x(), at.getZ() - stop.z()) <= 8;
    }

    // ---------- 서비스 이용료 (수리·치료·전당포·시청 주문) ----------

    private static void service(Ctx c, int n, int rounds) {
        var bots = LoadPhases.prepare(c, n);
        try {
            repair(c, n, rounds, bots);
            pawn(c, n, rounds, bots);
            guarded(c, "L-1-treatment-fee-" + n, () -> treatment(c, n, rounds, bots));
            guarded(c, "L-1-cityhall-order-" + n, () -> cityHallOrder(c, n, rounds, bots));
        } finally {
            quitAll(c, bots);
        }
    }

    /** 시나리오 밖(접속·임명·출근) 준비가 예외로 끝나도 다음 시나리오를 계속하도록 실패로 기록한다. */
    private static void guarded(Ctx c, String id, Runnable body) {
        try {
            body.run();
        } catch (RuntimeException e) {
            c.record(id, REFS, Status.FAIL, "준비 단계 예외: " + e);
        }
    }

    private static ItemStack damagedPickaxe() {
        var stack = new ItemStack(Material.DIAMOND_PICKAXE);
        stack.editMeta(Damageable.class, meta -> meta.setDamage(REPAIR_DAMAGE));
        return stack;
    }

    /** 수리비: 수리 스테이션 확인 단추를 N명이 같은 틱에 누른다. 결과(성공·파괴)와 관계없이 요금은 낸다. */
    private static void repair(Ctx c, int n, int rounds, List<Bot> bots) {
        String id = "L-1-repair-fee-" + n;
        c.scenario(id, REFS, () -> {
            for (var bot : bots) {
                c.setBalance(bot, 1_000_000);
            }
            var before = rowsBefore(c, bots, TX_REPAIR);
            long totalBefore = total(c, TX_REPAIR);
            var ledger = new Ledger();
            ledger.begin(c, bots);
            var meter = TickMeter.start(c);
            var burst = new Burst(meter);
            boolean flow = true;
            for (int round = 0; round < rounds; round++) {
                for (var bot : bots) {
                    c.clearInventory(bot);
                    c.run(() -> bot.player().getInventory().setItem(0, damagedPickaxe()));
                    c.console("shkrepair open station " + bot.name);
                }
                flow &= awaitTop(c, bots, 54);
                clickAll(c, bots, 0);
                flow &= awaitTop(c, bots, 27);
                burst.open();
                clickAll(c, bots, REPAIR_CONFIRM_OK);
                awaitTotal(c, TX_REPAIR, totalBefore + (long) n * (round + 1), 20_000);
                c.ticks(20);
                burst.close();
                closeAll(c, bots);
            }
            String ticks = meter.stop(c);
            var tally = tally(c, bots, before, TX_REPAIR, rounds, -REPAIR_FEE, ledger);
            var settled = ledger.settle(c, bots);
            c.check(id, REFS, settled.getKey() && tally.clean() && flow,
                    LoadPhases.summary(n, rounds, tally.failures(), burst.millis(), ticks, settled.getValue())
                            + ", 중복 " + tally.duplicates() + ", 확정 거래 " + tally.rows() + "/" + (long) n * rounds
                            + ", 요금 " + REPAIR_FEE + "원(노랑 구간 가정), 화면 열림=" + flow);
        });
    }

    /** 전당포 대리 감정: 시작 단추를 N명이 같은 틱에 누른다. 500원 출금, 국고 300원(감정료 60%), 판정 뒤 확정. */
    private static void pawn(Ctx c, int n, int rounds, List<Bot> bots) {
        String id = "L-1-pawn-appraisal-" + n;
        c.scenario(id, REFS, () -> {
            for (var bot : bots) {
                c.setBalance(bot, 1_000_000);
            }
            var before = rowsBefore(c, bots, TX_PAWN);
            long totalBefore = total(c, TX_PAWN);
            long treasuryBefore = treasury(c, TX_PAWN);
            var ledger = new Ledger();
            ledger.begin(c, bots);
            var meter = TickMeter.start(c);
            var burst = new Burst(meter);
            boolean flow = true;
            for (int round = 0; round < rounds; round++) {
                for (var bot : bots) {
                    c.clearInventory(bot);
                    c.give(bot, MAGNIFIER, 1);
                    c.give(bot, PAWN_TARGET, 1);
                    c.console("shkpawn open " + bot.name);
                }
                flow &= awaitTop(c, bots, 27);
                clickAll(c, bots, PAWN_SLOT_APPRAISE);
                c.ticks(10);
                burst.open();
                clickAll(c, bots, PAWN_SLOT_START);
                // 판정까지 appraisal.seconds(3)초: 확정되면 거래가 늘고, 도중에 취소되면 환불되어 늘지 않는다
                awaitTotal(c, TX_PAWN, totalBefore + (long) n * (round + 1), 30_000);
                c.ticks(20);
                burst.close();
                closeAll(c, bots);
            }
            String ticks = meter.stop(c);
            var tally = tally(c, bots, before, TX_PAWN, rounds, -PAWN_FEE, ledger);
            var settled = ledger.settle(c, bots);
            long treasuryDelta = treasury(c, TX_PAWN) - treasuryBefore;
            boolean treasuryOk = treasuryDelta == PAWN_TREASURY_SHARE * tally.rows();
            c.check(id, REFS, settled.getKey() && tally.clean() && flow && treasuryOk,
                    LoadPhases.summary(n, rounds, tally.failures(), burst.millis(), ticks, settled.getValue())
                            + ", 중복 " + tally.duplicates() + ", 확정 거래 " + tally.rows() + "/" + (long) n * rounds
                            + ", 국고 증가 " + treasuryDelta + " 기대 " + PAWN_TREASURY_SHARE * tally.rows() + ", 화면 열림=" + flow);
        });
    }

    /**
     * 일반 치료비: 환자 N명의 {@code /구급 치료수락}을 같은 틱에 낸다. 구급대원은 환자마다 한 명씩 N명(근무 중, 출근 처리)이 필요하다.
     * 환자 체력은 30%로 맞춰 low 요금(10,000원, 구급대원 2,000원, 국고 8,000원)이다.
     */
    private static void treatment(Ctx c, int n, int rounds, List<Bot> patients) {
        String id = "L-1-treatment-fee-" + n;
        var medics = new ArrayList<Bot>();
        int previousCap = -1;
        try {
            for (int i = 0; i < n; i++) {
                var medic = c.join("lm" + n + "_" + i);
                c.console("shktown-tutorial-complete " + medic.id);
                medics.add(medic);
            }
            boolean onDuty = true;
            for (var medic : medics) {
                c.console("shkcivil 임명 " + medic.name + " medical resident");
            }
            c.ticks(20);
            previousCap = raiseCap(c, medics.getFirst(), "medical", "chief", "resident", n);
            onDuty = previousCap > 0;
            for (var medic : medics) {
                onDuty &= clockIn(c, medic);
            }
            boolean duty = onDuty;
            var world = c.main(() -> Bukkit.getWorlds().getFirst());
            // 짝마다 멀리 떨어진 자리에 둔다 (치료는 4블록 안, 치료 중 제자리)
            for (int i = 0; i < n; i++) {
                double x = 400.5 + 8 * (i % 10);
                double z = 400.5 + 8 * (i / 10);
                int y = c.main(() -> world.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1);
                var at = new Stop("pair" + i, x, y, z);
                var medic = medics.get(i);
                place(c, patients.get(i), world, at, 0);
                c.run(() -> medic.player().teleport(new Location(world, at.x() + 1.5, at.y(), at.z())));
            }
            c.ticks(20);
            c.scenario(id, REFS, () -> {
                for (var patient : patients) {
                    c.setBalance(patient, 1_000_000);
                }
                for (var medic : medics) {
                    c.setBalance(medic, 0);
                }
                var before = rowsBefore(c, patients, TX_TREATMENT);
                long totalBefore = total(c, TX_TREATMENT);
                long treasuryBefore = treasury(c, TX_TREATMENT);
                var ledger = new Ledger();
                ledger.begin(c, patients);
                var medicLedger = new Ledger();
                medicLedger.begin(c, medics);
                var meter = TickMeter.start(c);
                var burst = new Burst(meter);
                for (int round = 0; round < rounds; round++) {
                    for (var patient : patients) {
                        c.console("shkvitals set " + patient.name + " health 30");
                    }
                    c.ticks(10);
                    c.run(() -> {
                        for (int i = 0; i < n; i++) {
                            var medic = medics.get(i).player();
                            medic.getInventory().setItemInMainHand(Ctx.item(SYRINGE, 1));
                            Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(medic, patients.get(i).player(), EquipmentSlot.HAND));
                        }
                    });
                    c.ticks(10);
                    burst.open();
                    LoadPhases.sameTick(c, patients, "구급 치료수락");
                    // 치료 시간(medical.yml treatment.seconds 5초) 뒤 정산된다
                    awaitTotal(c, TX_TREATMENT, totalBefore + (long) n * (round + 1), 40_000);
                    c.ticks(20);
                    burst.close();
                }
                String ticks = meter.stop(c);
                var tally = tally(c, patients, before, TX_TREATMENT, rounds, -TREATMENT_FEE, ledger);
                for (int i = 0; i < n; i++) {
                    medicLedger.add(medics.get(i), TREATMENT_MEDIC_SHARE * (rowsOf(c, patients.get(i), TX_TREATMENT) - before.get(patients.get(i).id)));
                }
                var settled = ledger.settle(c, patients);
                var medicSettled = medicLedger.settle(c, medics);
                long treasuryDelta = treasury(c, TX_TREATMENT) - treasuryBefore;
                long treasuryWant = (TREATMENT_FEE - TREATMENT_MEDIC_SHARE) * tally.rows();
                c.check(id, REFS, settled.getKey() && medicSettled.getKey() && tally.clean() && duty && treasuryDelta == treasuryWant,
                        LoadPhases.summary(n, rounds, tally.failures(), burst.millis(), ticks, settled.getValue())
                                + ", 대원 " + medicSettled.getValue() + ", 중복 " + tally.duplicates() + ", 확정 거래 " + tally.rows() + "/"
                                + (long) n * rounds + ", 국고 증가 " + treasuryDelta + " 기대 " + treasuryWant + ", 대원 출근=" + duty);
            });
        } finally {
            for (var medic : medics) {
                c.console("shkcivil 해임 " + medic.name + " 부하 측정 정리");
            }
            restoreCap(c, medics, "medical", "chief", previousCap);
            quitAll(c, medics);
        }
    }

    /**
     * 시청 물품 주문: 시청 공무원 N명이 같은 틱에 {@code /시청주문 확인}을 한다. 값은 플레이어가 아니라 시청 공금(cityhall)에서
     * 나가므로 공금 장부·창고 재고로 대조하고, 플레이어 잔액은 바뀌면 안 된다.
     */
    private static void cityHallOrder(Ctx c, int n, int rounds, List<Bot> bots) {
        String id = "L-1-cityhall-order-" + n;
        var plugin = Bukkit.getPluginManager().getPlugin("SHKTown");
        long price = plugin.getConfig().getLong("cityhall.shop.products." + ORDER_PRODUCT + ".price", -1);
        String fundQuery = "SELECT balance FROM treasury_accounts WHERE account_id = 'cityhall'";
        String rowsQuery = "SELECT COUNT(*) FROM treasury_entries WHERE account_id = 'cityhall' AND ref_key LIKE 'cityhall-shop:%'";
        String sumQuery = "SELECT COALESCE(SUM(delta), 0) FROM treasury_entries WHERE account_id = 'cityhall' AND ref_key LIKE 'cityhall-shop:%'";
        String stockQuery = "SELECT COALESCE(SUM(quantity), 0) FROM cityhall_stock";
        int previousCap = -1;
        try {
            boolean onDuty = true;
            for (var bot : bots) {
                c.console("shkcivil 임명 " + bot.name + " cityhall clerk");
            }
            c.ticks(20);
            previousCap = raiseCap(c, bots.getFirst(), "cityhall", "mayor", "clerk", n);
            onDuty = previousCap > 0;
            for (var bot : bots) {
                onDuty &= clockIn(c, bot);
            }
            boolean duty = onDuty;
            long fund = Math.max(price, 0) * ORDER_QUANTITY * n * rounds * 2;
            c.console("shktreasury deposit cityhall " + fund + " runtime-load");
            boolean funded = c.await(() -> c.coreScalar(fundQuery) >= fund, T);
            c.scenario(id, REFS, () -> {
                for (var bot : bots) {
                    c.setBalance(bot, 100_000);
                }
                var ledger = new Ledger();
                ledger.begin(c, bots);
                long rowsBefore = c.coreScalar(rowsQuery);
                long sumBefore = c.coreScalar(sumQuery);
                long stockBefore = c.coreScalar(stockQuery);
                var meter = TickMeter.start(c);
                var burst = new Burst(meter);
                var sample = new ArrayList<String>();
                for (int round = 0; round < rounds; round++) {
                    c.run(() -> bots.forEach(Bot::take));
                    LoadPhases.sameTick(c, bots, "시청주문 " + ORDER_PRODUCT + " " + ORDER_QUANTITY);
                    c.ticks(10);
                    burst.open();
                    LoadPhases.sameTick(c, bots, "시청주문 확인");
                    long want = rowsBefore + (long) n * (round + 1);
                    long end = System.currentTimeMillis() + 20_000;
                    while (c.coreScalar(rowsQuery) < want && System.currentTimeMillis() < end) {
                        Ctx.sleep(200);
                    }
                    c.ticks(20);
                    burst.close();
                    if (round == 0) {
                        sample.addAll(c.main(bots.getFirst()::take));
                    }
                }
                String ticks = meter.stop(c);
                long rows = c.coreScalar(rowsQuery) - rowsBefore;
                long sum = c.coreScalar(sumQuery) - sumBefore;
                long stock = c.coreScalar(stockQuery) - stockBefore;
                long attempts = (long) n * rounds;
                long failures = Math.max(0, attempts - rows);
                long duplicates = Math.max(0, rows - attempts);
                var settled = ledger.settle(c, bots); // 주문자 잔액은 그대로여야 한다
                boolean ok = price > 0 && duty && funded && settled.getKey() && failures == 0 && duplicates == 0
                        && sum == -price * ORDER_QUANTITY * rows && stock == (long) ORDER_QUANTITY * rows;
                c.check(id, REFS, ok,
                        LoadPhases.summary(n, rounds, (int) failures, burst.millis(), ticks, settled.getValue())
                                + ", 중복 " + duplicates + ", 주문 기록 " + rows + "/" + attempts + ", 공금 변화 " + sum + " 기대 "
                                + -price * ORDER_QUANTITY * rows + ", 재고 증가 " + stock + " 기대 " + (long) ORDER_QUANTITY * rows
                                + ", 공무 출근=" + duty + ", 공금 입금=" + funded + ", 첫 봇 1회차 응답=" + sample);
            });
        } finally {
            for (var bot : bots) {
                c.console("shkcivil 해임 " + bot.name + " 부하 측정 정리");
            }
            restoreCap(c, bots, "cityhall", "mayor", previousCap);
        }
    }

    // ---------- 공통 ----------

    private static final Pattern CAP = Pattern.compile("동시 출근 한도 (\\d+)명");

    /** 출근 성공 문구(messages.yml civil.clocked-in·already-on-duty)만 성공으로 본다. 한도 초과 거절에도 "출근"이 들어 있다. */
    private static boolean clockIn(Ctx c, Bot bot) {
        var said = c.commandAny(bot, "공무 출근", 5_000, "출근했어요", "이미 출근해 있어요", "동시 출근 한도");
        return Ctx.has(said, "출근했어요") || Ctx.has(said, "이미 출근해 있어요");
    }

    /**
     * 기관 동시 출근 한도를 {@code want}명 이상으로 올리고 이전 한도를 돌려준다. 실패하면 -1.
     * 기본 한도는 하한(civil-service.yml duty.min-cap 3)이라 N명 동시 측정에는 기관장이 한도를 올린 상황을 가정한다(QA 2026-12-20).
     * 실제 경로대로 첫 봇을 잠시 기관장으로 임명해 {@code /공무 정원}을 쓰고, 출근 전에 원래 직급으로 되돌린다(기관장은 출근하지 않는다).
     */
    private static int raiseCap(Ctx c, Bot head, String agency, String headRank, String rank, int want) {
        c.console("shkcivil 임명 " + head.name + " " + agency + " " + headRank);
        c.ticks(20);
        try {
            var shown = CAP.matcher(String.join("\n", c.commandAny(head, "공무 정원", 5_000, "동시 출근 한도")));
            if (!shown.find()) {
                return -1;
            }
            int previous = Integer.parseInt(shown.group(1));
            if (previous >= want) {
                return previous;
            }
            var set = c.commandAny(head, "공무 정원 " + want, 5_000, "동시 출근 한도를", "이상이어야");
            return Ctx.has(set, "동시 출근 한도를 " + want + "명") ? previous : -1;
        } finally {
            c.console("shkcivil 임명 " + head.name + " " + agency + " " + rank);
            c.ticks(20);
        }
    }

    /** 해임이 끝난 뒤 첫 봇을 다시 기관장으로 임명해 한도를 이전 값으로 되돌리고 해임한다. 바꾸지 않았으면 아무것도 하지 않는다. */
    private static void restoreCap(Ctx c, List<Bot> bots, String agency, String headRank, int previous) {
        if (previous <= 0 || bots.isEmpty()) {
            return;
        }
        var head = bots.getFirst();
        c.ticks(20);
        c.console("shkcivil 임명 " + head.name + " " + agency + " " + headRank);
        c.ticks(20);
        try {
            c.commandAny(head, "공무 정원 " + previous, 5_000, "동시 출근 한도를", "이상이어야");
        } finally {
            c.console("shkcivil 해임 " + head.name + " 부하 측정 정리");
        }
    }

    /** 측정 구간: 열린 동안의 틱만 평균에 넣고, 걸린 시간을 모은다. */
    private static final class Burst {
        private final TickMeter meter;
        private long nanos;
        private long started;

        Burst(TickMeter meter) {
            this.meter = meter;
            meter.recording(false);
        }

        void open() {
            started = System.nanoTime();
            meter.recording(true);
        }

        void close() {
            meter.recording(false);
            nanos += System.nanoTime() - started;
        }

        long millis() {
            return nanos / 1_000_000;
        }
    }

    /** 봇마다 확정 거래 수 점검 결과. 시도(봇당 회수)보다 모자라면 실패, 넘치면 중복이다. */
    private record Tally(int failures, int duplicates, long rows) {
        boolean clean() {
            return failures == 0 && duplicates == 0;
        }
    }

    /** 확정 거래 수를 센 뒤 그만큼의 {@code unit}(부호 포함)을 기대 잔액 변화로 장부에 올린다. */
    private static Tally tally(Ctx c, List<Bot> bots, Map<UUID, Long> before, String type, int attempts, long unit, Ledger ledger) {
        int failures = 0;
        int duplicates = 0;
        long rows = 0;
        for (var bot : bots) {
            long got = rowsOf(c, bot, type) - before.get(bot.id);
            rows += got;
            failures += (int) Math.max(0, attempts - got);
            duplicates += (int) Math.max(0, got - attempts);
            ledger.add(bot, unit * got);
        }
        return new Tally(failures, duplicates, rows);
    }

    static long rowsOf(Ctx c, Bot bot, String type) {
        return c.coreScalar("SELECT COUNT(*) FROM economy_transactions WHERE player_uuid = ? AND tx_type = ? AND state = 'CONFIRMED'",
                bot.id.toString(), type);
    }

    private static Map<UUID, Long> rowsBefore(Ctx c, List<Bot> bots, String type) {
        var before = new LinkedHashMap<UUID, Long>();
        for (var bot : bots) {
            before.put(bot.id, rowsOf(c, bot, type));
        }
        return before;
    }

    private static long total(Ctx c, String type) {
        return c.coreScalar("SELECT COUNT(*) FROM economy_transactions WHERE tx_type = ? AND state = 'CONFIRMED'", type);
    }

    /** 확정 거래가 목표 수에 닿을 때까지 기다린다. 조회는 메인 스레드가 아니라 이 스레드에서 해 측정을 흔들지 않는다. */
    private static void awaitTotal(Ctx c, String type, long target, long timeoutMillis) {
        long end = System.currentTimeMillis() + timeoutMillis;
        while (total(c, type) < target && System.currentTimeMillis() < end) {
            Ctx.sleep(200);
        }
    }

    /** 국고(중앙) 입금 합계. 출처 = 거래 유형. */
    private static long treasury(Ctx c, String source) {
        return c.coreScalar("SELECT COALESCE(SUM(delta), 0) FROM treasury_entries WHERE account_id = 'treasury' AND note = ?", source);
    }

    private static boolean awaitTop(Ctx c, List<Bot> bots, int size) {
        return c.await(() -> bots.stream().allMatch(bot -> bot.player().getOpenInventory().getTopInventory().getSize() == size), T);
    }

    /** 모든 봇이 같은 틱에 같은 칸을 누른다. */
    private static void clickAll(Ctx c, List<Bot> bots, int raw) {
        c.run(() -> {
            for (var bot : bots) {
                var view = bot.player().getOpenInventory();
                int top = view.getTopInventory().getSize();
                Bukkit.getPluginManager().callEvent(new org.bukkit.event.inventory.InventoryClickEvent(view,
                        raw < top ? org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER
                                : org.bukkit.event.inventory.InventoryType.SlotType.QUICKBAR, raw,
                        org.bukkit.event.inventory.ClickType.LEFT, org.bukkit.event.inventory.InventoryAction.PICKUP_ALL));
            }
        });
    }

    private static void closeAll(Ctx c, List<Bot> bots) {
        c.run(() -> bots.forEach(bot -> bot.player().closeInventory()));
    }

    private static void quitAll(Ctx c, List<Bot> bots) {
        for (var bot : bots) {
            c.run(bot::quit);
        }
    }
}
