package kr.shkworld.shktown.runtimetests;

import java.util.List;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/**
 * 도축장 (docs/specs/living/slaughter.md 8.2 "미검증(런타임)" 항목). 가짜 플레이어가 일반 플레이어 명령(/도축장)으로
 * 입장권 구매 → 입장 → 동물 생성 → 처치·보상 → 퇴장과 시간 초과·접속 종료·가상 체력 즉사·일일 입장 한도를 거친다.
 * 우리·제한시간은 run.ps1이 샌드박스용 skinning.yml(우리 3개, 제한 12초, 완료 대기 1초)로 덮어쓴다.
 */
final class SlaughterPhases {
    static final String REFS = "SLAUGHTER-REQ-005·006·008";
    static final String TICKET = "shktown:slaughter_ticket";
    static final String RAW_CHICKEN = "shktown:slaughter_raw_chicken";
    static final String CHICKEN_TAG = "shk_slaughter_chicken";
    static final NamespacedKey OWNER = new NamespacedKey("shktown", "slaughter_owner");
    static final long WAIT = 20_000;
    /** skinning.yml 샌드박스 우리의 퇴장 위치 (0, -60, 0). 입장 위치는 여기서 10블록 이상 떨어져 있다. */
    static final Location EXIT_REF = new Location(null, 0, -60, 0);

    private SlaughterPhases() {}

    static String run(Ctx c) {
        c.scenario("SL-boot", REFS, () -> {
            var bot = prepare(c, "sl_boot", false);
            var said = c.command(bot, "도축장 정보", "입장권", 5_000);
            c.check("SL-boot", REFS + " 명령 등록·도축 켜짐", Ctx.has(said, "입장권") || Ctx.has(said, "닭"), said.toString());
        });

        c.scenario("SL-no-license", REFS, () -> {
            var bot = prepare(c, "sl_nolic", false);
            c.setBalance(bot, 5_000_000);
            c.commandAny(bot, "도축장 입장권구매 추가 1", 8_000, "구매했", "입장권");
            c.await(() -> c.count(bot, TICKET) == 1, WAIT);
            var said = c.commandAny(bot, "도축장 입장 닭", 8_000, "라이센스");
            c.sleep(1_000);
            boolean licenseMsg = Ctx.has(said, "라이센스");
            c.check("SL-no-license", REFS + " 라이센스 없음: 입장 거부·입장권 유지",
                    licenseMsg && animals(c).isEmpty() && c.count(bot, TICKET) == 1,
                    said + " 입장권=" + c.count(bot, TICKET) + " 동물=" + animals(c).size());
        });

        var a = prepare(c, "sl_a", true);
        var b = prepare(c, "sl_b", true);

        c.scenario("SL-buy", REFS + " POL-035", () -> {
            c.setBalance(a, 5_000_000);
            c.commandAny(a, "도축장 입장권구매 기본 2", 8_000, "구매했");
            c.await(() -> c.count(a, TICKET) == 2, WAIT);
            boolean first = c.count(a, TICKET) == 2 && near(c.balance(a), 4_800_000);
            c.commandAny(a, "도축장 입장권구매 기본 2", 5_000, "하루");
            c.sleep(800);
            boolean overLimit = c.count(a, TICKET) == 2 && near(c.balance(a), 4_800_000);
            c.commandAny(a, "도축장 입장권구매 기본 0", 3_000, "수량은");
            c.sleep(500);
            boolean zero = c.count(a, TICKET) == 2;
            c.commandAny(a, "도축장 입장권구매 기본 1", 8_000, "구매했");
            c.await(() -> c.count(a, TICKET) == 3, WAIT);
            c.commandAny(a, "도축장 입장권구매 기본 1", 5_000, "하루");
            c.sleep(800);
            boolean basicFull = c.count(a, TICKET) == 3 && near(c.balance(a), 4_700_000);
            c.commandAny(a, "도축장 입장권구매 추가 2", 8_000, "구매했");
            c.await(() -> c.count(a, TICKET) == 5, WAIT);
            boolean extra = c.count(a, TICKET) == 5 && near(c.balance(a), 4_300_000);
            c.check("SL-buy", REFS + " 기본 하루 3장 한도·추가 무제한·수량 0 거부",
                    first && overLimit && zero && basicFull && extra,
                    "first=" + first + " overLimit=" + overLimit + " zero=" + zero + " basicFull=" + basicFull + " extra="
                            + extra + " 입장권=" + c.count(a, TICKET) + " 잔액=" + c.balance(a));
        });

        c.scenario("SL-enter-clear", REFS + " REQ-005·006 보상", () -> {
            c.commandAny(a, "도축장 입장 닭", 8_000, "입장했");
            boolean entered = c.await(() -> animals(c).size() == 10 && c.main(() -> a.player().getLocation()
                    .distance(new Location(a.player().getWorld(), 10, -60, 4)) < 6), WAIT);
            var mine = animalsOf(c, a);
            boolean marked = mine.size() == 10;
            int tickets = c.count(a, TICKET);
            c.check("SL-enter", REFS + " 입장: 닭 10마리 생성·입장권 1장 차감·우리로 이동",
                    entered && marked && tickets == 4, "동물=" + mine.size() + " 입장권=" + tickets);
            // HUD 값은 PlaceholderAPI를 거쳐 읽는다: 모듈 값이 아니라 실제 BetterHud가 받는 경로 (QA L4-16)
            if (org.bukkit.Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
                var hud = c.main(() -> me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(
                        org.bukkit.Bukkit.getOfflinePlayer(a.id), "%shktown_slaughter_count%|%shktown_slaughter_time_total%"));
                c.check("SL-hud-placeholders", "SLAUGHTER-DEC-013 도축 HUD 값이 PAPI로 나온다", hud.equals("0/10|12"), hud);
            }

            // 동물을 바라봐도 공격 방법 안내가 뜨지 않는다. 칼을 들었을 때와 빈손일 때 모두 본다
            c.run(a::take);
            for (var held : new org.bukkit.inventory.ItemStack[] {null, Ctx.item(KNIFE, 1)}) {
                c.run(() -> {
                    a.player().getInventory().setItemInMainHand(held);
                    var eye = a.player().getEyeLocation();
                    var look = eye.clone().setDirection(mine.getFirst().getLocation().add(0, 0.3, 0).toVector().subtract(eye.toVector()));
                    a.player().setRotation(look.getYaw(), look.getPitch());
                });
                c.ticks(40);
            }
            c.run(() -> a.player().getInventory().setItemInMainHand(null));
            var hints = c.main(a::take);
            c.check("SL-no-attack-hint", "프리알파 재검증 54", hints.stream().noneMatch(line -> line.contains("공격") || line.contains("좌클릭")),
                    "받은 글=" + hints);

            // 다른 플레이어가 세션 동물을 칠 수 없다 (세션 격리)
            var victim = mine.getFirst();
            double before = c.main(victim::getHealth);
            c.run(() -> victim.damage(5, b.player()));
            c.ticks(4);
            c.check("SL-isolation", REFS + " 세션 격리: 소유자가 아니면 피해 없음", c.main(victim::getHealth) == before,
                    "체력 " + before + " → " + c.main(victim::getHealth));

            // 두 번째 플레이어는 다른 우리로 동시에 입장한다
            c.commandAny(b, "도축장 입장권구매 기본 1", 8_000, "구매했");
            c.await(() -> c.count(b, TICKET) == 1, WAIT);
            c.commandAny(b, "도축장 입장 닭", 8_000, "입장했");
            boolean second = c.await(() -> animals(c).size() == 20, WAIT);
            var mineB = animalsOf(c, b);
            c.check("SL-concurrent", REFS + " 동시 입장: 다른 우리·동물 소유자 분리", second && mineB.size() == 10
                    && mine.stream().noneMatch(mineB::contains), "전체=" + animals(c).size() + " B=" + mineB.size());

            // 처치: 소유자가 모두 잡으면 보상과 함께 퇴장
            c.run(() -> {
                a.player().getInventory().setItem(8, Ctx.item(KNIFE, 1));
                a.player().getInventory().setHeldItemSlot(8);
                victim.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).setBaseValue(200);
                victim.setHealth(200);
            });
            for (int i = 0; i < 3; i++) {
                c.run(() -> a.player().attack(victim));
                c.ticks(15);
            }
            int struck = Phases.damage(c, a);
            double hurt = c.main(victim::getHealth);
            a.sounds.clear();
            for (var animal : mine) {
                c.run(() -> {
                    ((org.bukkit.entity.LivingEntity) animal).setHealth(1); // 칼을 들면 피해가 칼의 공격력으로 정해진다
                    animal.damage(1, a.player());
                });
            }
            int slain = Phases.damage(c, a);
            c.check("WEAR-slaughter", "프리알파 결과 78", hurt < 200 && struck == 0 && slain == 10,
                    "세 번 때린 뒤=" + struck + "(동물 체력 " + hurt + ") 10마리 잡은 뒤=" + slain);
            boolean ding = c.await(() -> a.sounds.contains("minecraft:entity.experience_orb.pickup"), 5_000);
            c.check("SL-xp-sound", "프리알파 재검증 58", ding, "경험치를 얻을 때 들린 소리=" + new java.util.TreeSet<>(a.sounds));
            c.run(() -> a.player().getInventory().setItem(8, null));
            boolean left = c.await(() -> exited(a), WAIT);
            c.sleep(500);
            int meat = c.count(a, RAW_CHICKEN);
            c.check("SL-clear", REFS + " 전부 처치: 고기 지급·퇴장·내 동물 제거(상대 세션은 유지)",
                    left && meat >= 10 && animalsOf(c, a).isEmpty() && animalsOf(c, b).size() == 10,
                    "퇴장=" + left + " 닭고기=" + meat + " 남은 내 동물=" + animalsOf(c, a).size() + " B 동물="
                            + animalsOf(c, b).size());

            // B는 /도축장 나가기로 나온다
            c.commandAny(b, "도축장 나가기", 5_000, "나왔");
            boolean bOut = c.await(() -> exited(b) && animals(c).isEmpty(), WAIT);
            c.check("SL-leave-command", REFS + " /도축장 나가기: 동물 제거·퇴장·입장권 환불 없음",
                    bOut && c.count(b, TICKET) == 0, "퇴장=" + bOut + " 입장권=" + c.count(b, TICKET));
        });

        c.scenario("SL-timeout", REFS + " REQ-008 시간 초과", () -> {
            int before = c.count(a, TICKET);
            c.commandAny(a, "도축장 입장 닭", 8_000, "입장했");
            c.await(() -> animalsOf(c, a).size() == 10, WAIT);
            boolean back = c.await(() -> exited(a) && animalsOf(c, a).isEmpty(), 30_000);
            c.check("SL-timeout", REFS + " 제한시간 12초 경과: 퇴장·동물 제거·입장권 환불 없음",
                    back && c.count(a, TICKET) == before - 1, "퇴장=" + back + " 입장권 " + before + " → " + c.count(a, TICKET));
        });

        c.scenario("SL-defeat", REFS + " 가상 체력 즉사 = 서버 공통 사망", () -> {
            c.setBalance(a, 1_000_000);
            double money = c.balance(a);
            c.commandAny(a, "도축장 입장 닭", 8_000, "입장했");
            c.await(() -> animalsOf(c, a).size() == 10, WAIT);
            var attacker = animalsOf(c, a).getFirst();
            double hp = c.main(() -> a.player().getHealth());
            c.run(() -> {
                // 평화로움에서는 서버가 몹의 피해를 없애 이 시험의 연속 타격이 닿지 않는다 (반격은 SL-peaceful이 확인한다)
                var world = a.player().getWorld();
                var difficulty = world.getDifficulty();
                world.setDifficulty(org.bukkit.Difficulty.EASY);
                for (int i = 0; i < 120 && attacker.isValid(); i++) {
                    a.player().setNoDamageTicks(0);
                    a.player().damage(1, attacker);
                }
                world.setDifficulty(difficulty);
            });
            // 「라이센스/도축업」 "사망 시 … 서버 공통 사망 시스템에 따른다" (PM 2026-12-16): 페널티 5% [임시], 병원(설정 없음 → 월드 스폰)
            boolean out = c.await(() -> animalsOf(c, a).isEmpty() && c.main(() -> a.player().getLocation()
                    .distance(a.player().getWorld().getSpawnLocation()) < 3), WAIT);
            double after = c.main(() -> a.player().getHealth());
            double expected = money - Math.floor(money * 0.05);
            boolean charged = c.await(() -> near(c.balance(a), expected), WAIT); // 페널티는 비동기 출금
            c.check("SL-defeat", REFS + " 가상 체력 즉사: 실제 사망 없이 세션 종료, 공통 사망(병원 이동·페널티 5%)",
                    out && charged && after == hp && c.main(() -> a.player().isOnline() && !a.player().isDead()),
                    "세션종료·병원=" + out + " 잔액 " + money + " → " + c.balance(a) + "(기대 " + expected + ") 바닐라체력 "
                            + hp + " → " + after);
        });

        // 대표님 서버는 평화로움이다: 몹이 플레이어를 때리지 못하므로 Core가 반격을 대신한다 (SLAUGHTER-RISK-006)
        for (var kind : List.of("닭", "돼지")) {
            c.scenario("SL-peaceful-" + kind, REFS + " 평화로움 반격", () -> peaceful(c, kind));
        }

        c.scenario("SL-quit", REFS + " 접속 종료", () -> {
            var d = prepare(c, "sl_quit", true);
            c.setBalance(d, 5_000_000);
            c.commandAny(d, "도축장 입장권구매 기본 1", 8_000, "구매했");
            c.await(() -> c.count(d, TICKET) == 1, WAIT);
            c.commandAny(d, "도축장 입장 닭", 8_000, "입장했");
            boolean in = c.await(() -> animalsOf(c, d).size() == 10, WAIT);
            c.run(d::quit);
            boolean gone = c.await(() -> animals(c).isEmpty(), WAIT);
            c.check("SL-quit", REFS + " 접속 종료: 동물 제거·우리 반납", in && gone, "입장=" + in + " 남은 동물=" + animals(c).size());
            // QA S-2: 접속 종료 중 출구 이동이 실제로 저장됐는가 → 같은 계정으로 다시 접속하면 출구에 있다
            var d2 = c.join("sl_quit");
            boolean rejoinedAtExit = c.await(() -> exited(d2), WAIT);
            c.check("SL-quit-rejoin", REFS + " 접속 종료 뒤 재접속 위치 = 출구 (QA S-2)", rejoinedAtExit,
                    "재접속 위치=" + c.main(() -> d2.player().getLocation().toVector()));
            c.run(d2::quit);
            var e = prepare(c, "sl_after", true);
            c.setBalance(e, 5_000_000);
            c.commandAny(e, "도축장 입장권구매 기본 1", 8_000, "구매했");
            c.await(() -> c.count(e, TICKET) == 1, WAIT);
            c.commandAny(e, "도축장 입장 닭", 8_000, "입장했");
            boolean reused = c.await(() -> animalsOf(c, e).size() == 10, WAIT);
            c.commandAny(e, "도축장 나가기", 5_000, "나왔");
            c.await(() -> animals(c).isEmpty(), WAIT);
            c.check("SL-pen-release", REFS + " 접속 종료 뒤 우리 재사용", reused, "재입장=" + reused);
        });

        c.scenario("SL-join-inside", REFS + " 세션 없이 우리 안에서 접속 → 출구 (QA S-3)", () -> {
            // 크래시로 세션이 사라졌는데 저장된 위치가 우리 안인 상황: 세션 없이 우리 안에서 나갔다가 다시 접속한다
            var g = c.join("sl_inside");
            c.run(() -> g.player().teleport(new Location(g.player().getWorld(), 10.5, -60, 10.5)));
            c.ticks(5);
            c.run(g::quit);
            var g2 = c.join("sl_inside");
            boolean moved = c.await(() -> exited(g2), WAIT);
            boolean told = c.await(() -> g2.saw("출구로 이동했"), WAIT);
            // 우리 밖(스폰 근처)에서 접속한 사람은 옮기지 않는다
            var h = c.join("sl_outside");
            c.run(() -> h.player().teleport(new Location(h.player().getWorld(), 0.5, -60, 30.5)));
            c.ticks(5);
            c.run(h::quit);
            var h2 = c.join("sl_outside");
            c.ticks(20);
            boolean stayed = c.main(() -> Math.abs(h2.player().getLocation().getZ() - 30.5) < 1) && !h2.saw("출구로 이동했");
            c.check("SL-join-inside", REFS + " 세션 없이 우리 안 접속 → 출구, 우리 밖은 그대로 (QA S-3)", moved && told && stayed,
                    "출구 이동=" + moved + " 안내=" + told + " 우리 밖 유지=" + stayed);
            c.run(g2::quit);
            c.run(h2::quit);
        });

        c.scenario("SL-daily-entries", REFS + " POL-036 일일 입장 한도", () -> {
            var f = prepare(c, "sl_limit", true);
            c.setBalance(f, 5_000_000);
            c.commandAny(f, "도축장 입장권구매 추가 4", 8_000, "구매했");
            c.await(() -> c.count(f, TICKET) == 4, WAIT);
            for (int i = 0; i < 3; i++) {
                c.commandAny(f, "도축장 입장 닭", 8_000, "입장했");
                c.await(() -> animalsOf(c, f).size() == 10, WAIT);
                c.commandAny(f, "도축장 나가기", 5_000, "나왔");
                c.await(() -> exited(f) && animalsOf(c, f).isEmpty(), WAIT);
            }
            int afterThree = c.count(f, TICKET);
            var said = c.commandAny(f, "도축장 입장 닭", 8_000, "모두 사용했");
            c.sleep(1_000);
            boolean denied = animalsOf(c, f).isEmpty() && c.count(f, TICKET) == afterThree;
            c.check("SL-entry-limit", REFS + " 하루 3회 초과 입장 거부: 동물 없음·입장권 미차감",
                    afterThree == 1 && denied, "3회 후 입장권=" + afterThree + " 4회째 입장권=" + c.count(f, TICKET) + " " + said);
            c.console("도축장관리 입장초기화 " + f.name + " " + Ctx.ADMIN_REASON);
            c.sleep(1_500);
            c.commandAny(f, "도축장 입장 닭", 8_000, "입장했");
            boolean again = c.await(() -> animalsOf(c, f).size() == 10, WAIT);
            c.commandAny(f, "도축장 나가기", 5_000, "나왔");
            c.check("SL-entry-reset", REFS + " 관리자 입장초기화 뒤 다시 입장", again, "재입장=" + again);
        });

        // SLAUGHTER-DEC-005: 120만 원 + E급 나무원목 60 + 석탄 60, 선행 라이센스 벌목·채광·낚시 8급 이하. 실패하면 돈·재료 그대로.
        c.scenario("SL-license-purchase", "SLAUGHTER-DEC-005, REQ-001", () -> {
            var p = c.join("sl_lbuy");
            c.clearInventory(p);
            c.setBalance(p, 1_200_000);
            c.give(p, "shktown:log_e", 60);
            c.give(p, "shktown:mining_coal", 60);
            var noPre = c.commandAny(p, "도축 라이센스구매", 8_000, "조건이 부족", "구매했");
            c.sleep(1_000);
            c.check("SL-buy-no-prerequisite", "SLAUGHTER-DEC-005", // 부족한 것만 안내한다(qa-followup D6-d): 선행 라이센스는 나오고 재료(석탄·원목)는 나오지 않는다
                    Ctx.has(noPre, "조건이 부족") && Ctx.has(noPre, "선행 라이센스") && !Ctx.has(noPre, "석탄") && skinningRows(c, p) == 0
                    && c.balance(p) == 1_200_000 && c.count(p, "shktown:log_e") == 60 && c.count(p, "shktown:mining_coal") == 60,
                    "선행 라이센스 없음: " + noPre + " 행=" + skinningRows(c, p) + " 잔액=" + c.balance(p));
            for (var id : List.of("woodcutting", "mining", "fishing")) {
                c.console("shklicense give " + p.name + " " + id);
            }
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id IN "
                    + "('woodcutting','mining','fishing')", p.id.toString()) == 3, WAIT);
            for (var id : List.of("woodcutting", "mining", "fishing")) {
                Phases.setGrade(c, p, id, 8, 0);
            }
            c.clearInventory(p);
            c.give(p, "shktown:log_e", 60);
            c.give(p, "shktown:mining_coal", 59);
            var lack = c.commandAny(p, "도축 라이센스구매", 8_000, "조건이 부족", "구매했");
            c.sleep(1_000);
            c.check("SL-buy-lack-material", "SLAUGHTER-DEC-005", Ctx.has(lack, "조건이 부족") && Ctx.has(lack, "석탄 59/60") && !Ctx.has(lack, "선행 라이센스") && skinningRows(c, p) == 0
                    && c.balance(p) == 1_200_000 && c.count(p, "shktown:mining_coal") == 59,
                    "석탄 59개: " + lack + " 행=" + skinningRows(c, p) + " 잔액=" + c.balance(p));
            c.give(p, "shktown:mining_coal", 1);
            var ok = c.commandAny(p, "도축 라이센스구매", 8_000, "구매했", "충족하지 못했");
            c.await(() -> skinningRows(c, p) == 1, WAIT);
            c.check("SL-buy-license", "SLAUGHTER-DEC-005", Ctx.has(ok, "구매했") && Phases.grade(c, p, "skinning") == 9
                    && c.balance(p) == 0 && c.count(p, "shktown:log_e") == 0 && c.count(p, "shktown:mining_coal") == 0,
                    ok + " 등급=" + Phases.grade(c, p, "skinning") + " 잔액=" + c.balance(p));
            c.setBalance(p, 1_200_000);
            c.give(p, "shktown:log_e", 60);
            c.give(p, "shktown:mining_coal", 60);
            var again = c.commandAny(p, "도축 라이센스구매", 8_000, "이미", "구매했");
            c.sleep(1_000);
            c.check("SL-buy-owned", "SLAUGHTER-DEC-005", Ctx.has(again, "이미") && c.balance(p) == 1_200_000
                    && c.count(p, "shktown:log_e") == 60, "보유 중 재구매: " + again + " 잔액=" + c.balance(p));
        });

        // 승급 9→8: XP 1,000 + 600,000원, 재료 없음 (slaughter.md REQ-002).
        c.scenario("SL-promotion", "SLAUGHTER-REQ-002", () -> {
            var p = prepare(c, "sl_promo", true);
            c.await(() -> skinningRows(c, p) == 1, WAIT);
            Phases.setGrade(c, p, "skinning", 9, 999);
            c.setBalance(p, 600_000);
            c.run(() -> p.player().saveData());
            var lackXp = c.commandAny(p, "도축승급", 15_000, "승급했", "부족", "충족", "취소");
            c.sleep(1_000);
            c.check("SL-promote-lack-xp", "SLAUGHTER-REQ-002", Phases.grade(c, p, "skinning") == 9 && c.balance(p) == 600_000,
                    "XP 999: " + lackXp + " 등급=" + Phases.grade(c, p, "skinning") + " 잔액=" + c.balance(p));
            Phases.setGrade(c, p, "skinning", 9, 1_000);
            c.setBalance(p, 599_999);
            var lackMoney = c.commandAny(p, "도축승급", 15_000, "승급했", "부족", "충족", "취소");
            c.sleep(1_000);
            c.check("SL-promote-lack-money", "SLAUGHTER-REQ-002", Phases.grade(c, p, "skinning") == 9 && c.balance(p) == 599_999,
                    "599,999원: " + lackMoney + " 등급=" + Phases.grade(c, p, "skinning") + " 잔액=" + c.balance(p));
            c.setBalance(p, 600_000);
            var ok = c.commandAny(p, "도축승급", 15_000, "승급했", "부족", "충족", "취소");
            c.await(() -> Phases.grade(c, p, "skinning") == 8, WAIT);
            c.check("SL-promote", "SLAUGHTER-REQ-002", Phases.grade(c, p, "skinning") == 8 && c.balance(p) == 0,
                    ok + " 등급=" + Phases.grade(c, p, "skinning") + " 잔액=" + c.balance(p) + " XP=" + Phases.xp(c, p, "skinning"));
        });

        // 칼 구매: 라이센스가 있어야 하고 20만 원 (skinning.yml basic-tool).
        c.scenario("SL-knife", "SLAUGHTER-DEC-011", () -> {
            var none = prepare(c, "sl_kno", false);
            c.setBalance(none, 200_000);
            // SLAUGHTER-REQ-010: 칼은 라이센스 없이 돈만 있으면 산다 (라이센스는 입장권·입장에만 필요).
            var bought = c.commandAny(none, "도축 칼구매", 8_000, "구매했", "실패");
            c.await(() -> c.count(none, KNIFE) == 1, WAIT);
            c.check("SL-knife-no-license", "SLAUGHTER-REQ-010", Ctx.has(bought, "구매했") && c.count(none, KNIFE) == 1
                    && c.balance(none) == 0 && skinningRows(c, none) == 0,
                    "라이센스 없이 구매: " + bought + " 칼=" + c.count(none, KNIFE) + " 잔액=" + c.balance(none));
            var p = prepare(c, "sl_kyes", true);
            c.setBalance(p, 200_000);
            var ok = c.commandAny(p, "도축 칼구매", 8_000, "구매했", "실패");
            c.await(() -> c.count(p, KNIFE) == 1, WAIT);
            c.check("SL-knife-buy", "SLAUGHTER-DEC-011", c.count(p, KNIFE) == 1 && c.balance(p) == 0,
                    ok + " 칼=" + c.count(p, KNIFE) + " 잔액=" + c.balance(p));
            c.setBalance(p, 100_000);
            var poor = c.commandAny(p, "도축 칼구매", 8_000, "실패", "구매했");
            c.sleep(1_000);
            c.check("SL-knife-no-money", "SLAUGHTER-DEC-011", c.count(p, KNIFE) == 1 && c.balance(p) == 100_000,
                    "잔액 부족: " + poor + " 칼=" + c.count(p, KNIFE) + " 잔액=" + c.balance(p));
        });

        // 시연 경로(도축) 연결: 비OP 한 계정이 도축 라이센스 구매 → 칼 구매 → 입장권 구매 → 입장 → 처치 → 고기 → 상점 판매 → 잔액 증가.
        // 선행 라이센스(벌목·채광·낚시 8급)는 개발자 명령으로 미리 지급한다(실제로는 각 직업 승급으로 얻는다).
        // 동물 처치는 데미지 호출 모사이고, 우리 위치·NPC·상점 화면 클릭은 클라이언트 UNVERIFIED.
        c.scenario("ROUTE-slaughter-flow", "시연 경로 도축, SLAUGHTER-DEC-005·011, REQ-005·006·012", () -> {
            if (!"ALLOWED".equals(Phases.breakerState(c))) {
                var admin = c.join(Phases.ADMIN_NAME, Phases.ADMIN_PERMS);
                c.await(() -> "BLOCKED".equals(Phases.breakerState(c)) || "ALLOWED".equals(Phases.breakerState(c)), 90_000);
                long version = c.coreScalar("SELECT version FROM market_breaker");
                c.command(admin, "shkmarket reset " + version + " S8 도축 상점 확인", "v", WAIT);
                c.await(() -> "ALLOWED".equals(Phases.breakerState(c)), WAIT);
            }
            var p = c.join("sl_route");
            c.clearInventory(p);
            for (var id : List.of("woodcutting", "mining", "fishing")) {
                c.console("shklicense give " + p.name + " " + id);
            }
            c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id IN "
                    + "('woodcutting','mining','fishing')", p.id.toString()) == 3, WAIT);
            for (var id : List.of("woodcutting", "mining", "fishing")) {
                Phases.setGrade(c, p, id, 8, 0);
            }
            c.clearInventory(p);
            c.give(p, "shktown:log_e", 60);
            c.give(p, "shktown:mining_coal", 60);
            c.setBalance(p, 1_500_000);
            var license = c.commandAny(p, "도축 라이센스구매", 8_000, "구매했", "충족하지 못했");
            c.await(() -> skinningRows(c, p) == 1, WAIT);
            var knife = c.commandAny(p, "도축 칼구매", 8_000, "구매했", "실패");
            c.await(() -> c.count(p, KNIFE) == 1, WAIT);
            var ticket = c.commandAny(p, "도축장 입장권구매 기본 1", 8_000, "구매했");
            c.await(() -> c.count(p, TICKET) == 1, WAIT);
            boolean paid = near(c.balance(p), 0);
            c.commandAny(p, "도축장 입장 닭", 8_000, "입장했");
            boolean entered = c.await(() -> animalsOf(c, p).size() == 10 && c.main(() -> p.player().getLocation()
                    .distance(new Location(p.player().getWorld(), 10, -60, 4)) < 6), WAIT);
            var mine = animalsOf(c, p);
            // 도축 칼을 든 채 때리면 전투 규칙이 피해를 칼 고정 피해(10)로 바꾸므로 한 번에 죽지 않는다. 실제처럼 여러 번 친다.
            int swings = 0;
            while (swings++ < 30 && !c.main(() -> mine.stream().noneMatch(x -> x.isValid() && !x.isDead()))) {
                for (var animal : mine) {
                    c.run(() -> {
                        if (animal.isValid() && !animal.isDead()) {
                            animal.setNoDamageTicks(0);
                            animal.damage(1000, p.player());
                        }
                    });
                }
                c.ticks(6);
            }
            boolean left = c.await(() -> exited(p), WAIT);
            c.sleep(500);
            int meat = c.count(p, RAW_CHICKEN);
            String diag = meat >= 10 ? "" : " 진단: 타격 라운드=" + swings + " 내 동물=" + mine.size() + " 인벤토리=" + c.main(() -> java.util.Arrays.stream(
                            p.player().getInventory().getContents()).filter(java.util.Objects::nonNull).map(i -> i.getType() + "x"
                            + i.getAmount()).toList()) + " 로그=" + c.serverLog().lines().filter(l -> l.contains("도축")
                            || l.contains(p.name)).skip(Math.max(0, 0)).limit(12).toList();
            double before = c.balance(p);
            var sold = c.main(() -> {
                var shop = cn.superiormc.ultimateshop.managers.ConfigManager.configManager.getShop("shk_slaughter");
                if (shop == null) {
                    return "상점 없음";
                }
                return cn.superiormc.ultimateshop.methods.Product.SellProductMethod
                        .startSell(shop.getProduct("A"), p.player(), true, false, 1).getStatus().name();
            });
            double after = c.balance(p);
            c.check("ROUTE-slaughter-flow", "시연 경로 도축", Ctx.has(license, "구매했") && Ctx.has(knife, "구매했")
                            && Ctx.has(ticket, "구매했") && paid && entered && left && meat >= 10 && sold.equals("DONE")
                            && after > before && c.count(p, RAW_CHICKEN) == meat - 1,
                    "라이센스=" + license + " 칼=" + knife + " 입장권=" + ticket + " 잔액 0=" + paid + " 입장=" + entered + " 퇴장="
                            + left + " 닭고기=" + meat + " 판매=" + sold + " 잔액 " + before + "→" + after + diag);
        });

        // POLICIES-POL-069: 입장권은 거래할 수 있다. 구매자가 아닌 사람이 받은 입장권으로 입장한다.
        // 플레이어 거래(AxTrade)는 샌드박스에 없어 가방 사이 이동으로 모사한다. 거래 불가 표식이 없는지도 본다.
        c.scenario("SL-ticket-trade", "POLICIES-POL-069", () -> {
            var giver = prepare(c, "sl_giver", false);
            var taker = prepare(c, "sl_taker", true);
            c.commandAny(giver, "도축장 입장권구매 추가 1", 8_000, "구매했");
            boolean bought = c.await(() -> c.count(giver, TICKET) == 1, WAIT);
            var untradable = new NamespacedKey("shktown", "untradable");
            boolean noMark = c.main(() -> {
                // 입장권만 본다. 접속 때 받는 스마트폰(거래 불가가 맞음, ⑰ 병합 뒤)은 대상이 아니다 (2026-12-17 Core)
                for (var stack : giver.player().getInventory().getContents()) {
                    if (stack != null && !stack.isEmpty() && stack.hasItemMeta()
                            && CraftEngineItems.getCustomItemId(stack) != null
                            && CraftEngineItems.getCustomItemId(stack).toString().equals(TICKET)
                            && stack.getItemMeta().getPersistentDataContainer().has(untradable)) {
                        return false;
                    }
                }
                return true;
            });
            c.run(() -> {
                var inventory = giver.player().getInventory();
                for (int slot = 0; slot < inventory.getSize(); slot++) {
                    var stack = inventory.getItem(slot);
                    var key = stack == null || stack.isEmpty() ? null
                            : net.momirealms.craftengine.bukkit.api.CraftEngineItems.getCustomItemId(stack);
                    if (key != null && TICKET.equals(key.toString())) {
                        inventory.setItem(slot, null);
                        taker.player().getInventory().addItem(stack);
                        break;
                    }
                }
            });
            boolean moved = c.await(() -> c.count(giver, TICKET) == 0 && c.count(taker, TICKET) == 1, WAIT);
            var said = c.commandAny(taker, "도축장 입장 닭", 8_000, "입장했", "입장권");
            boolean entered = c.await(() -> animalsOf(c, taker).size() == 10, WAIT) && c.count(taker, TICKET) == 0;
            c.commandAny(taker, "도축장 나가기", 5_000, "나왔");
            boolean out = c.await(() -> exited(taker) && animalsOf(c, taker).isEmpty(), WAIT);
            c.check("SL-ticket-trade", "POLICIES-POL-069 받은 입장권으로 입장·차감, 거래 불가 표식 없음",
                    bought && noMark && moved && entered && out,
                    "구매=" + bought + " 표식 없음=" + noMark + " 이동=" + moved + " 입장·차감=" + entered + " 퇴장=" + out
                            + " 안내=" + said);
        });

        c.scenario("SL-rooms", "개발자 요청 2026-12-23 방 복제", () -> rooms(c));
        // 소 우리는 방 복제가 등록한 방을 쓴다
        c.scenario("SL-peaceful-소", REFS + " 평화로움 반격", () -> peaceful(c, "소"));

        return "slaughter";
    }

    /**
     * 소 방: 배포 기본 설정(pen-rooms.cow.count 5) 그대로 지점 네 개만 {@code /shkmap set}으로 등록한다. 방 간격은 16블록.
     * 3번 방의 입장 위치를 막아 짓지 않은 방으로는 보내지 않고 입장권을 돌려주는지도 본다.
     */
    private static void rooms(Ctx c) {
        var admin = c.join("sl_admin", "shktown.mapsetup", "shktown.admin");
        var world = c.main(() -> Bukkit.getWorlds().getFirst());
        var info = c.commandAny(admin, "도축장 정보", 5_000, "소");
        boolean closed = info.stream().anyMatch(line -> line.contains("소") && line.contains("빈 우리 0개"));
        register(c, admin, "pen_cow_1_spawn", new Location(world, 40.7, -60, 60.5));
        register(c, admin, "pen_cow_1_entry", new Location(world, 40.5, -60, 54.5));
        register(c, admin, "pen_cow_1_exit", new Location(world, 0.5, -60, 0.5));
        register(c, admin, "pen_cow_2_spawn", new Location(world, 56.2, -60, 60.5));
        var opened = c.commandAny(admin, "도축장 정보", 5_000, "소");
        boolean five = opened.stream().anyMatch(line -> line.contains("소") && line.contains("빈 우리 5개"));

        var bots = List.of(prepare(c, "sl_room1", true), prepare(c, "sl_room2", true), prepare(c, "sl_room3", true));
        for (var bot : bots) {
            c.commandAny(bot, "도축장 입장권구매 추가 3", 8_000, "구매했");
            c.await(() -> c.count(bot, TICKET) == 3, WAIT);
        }
        var blocked = new Location(world, 72.5, -59, 54.5);
        c.run(() -> blocked.getBlock().setType(org.bukkit.Material.STONE));
        boolean first = enters(c, bots.get(0), new Location(world, 40.5, -60, 54.5));
        boolean second = enters(c, bots.get(1), new Location(world, 56.5, -60, 54.5));
        boolean separate = c.main(() -> cows(world, bots.get(0)) == 10 && cows(world, bots.get(1)) == 10);
        var refused = c.commandAny(bots.get(2), "도축장 입장 소", 8_000, "되돌렸");
        boolean refunded = Ctx.has(refused, "되돌렸") && c.await(() -> c.count(bots.get(2), TICKET) == 3, 5_000)
                && c.main(() -> cows(world, bots.get(2)) == 0);
        c.run(() -> blocked.getBlock().setType(org.bukkit.Material.AIR));
        c.commandAny(bots.get(0), "도축장 나가기", 5_000, "나왔");
        c.commandAny(bots.get(1), "도축장 나가기", 5_000, "나왔");
        boolean out = c.await(() -> exited(bots.get(0)) && exited(bots.get(1)), WAIT);
        c.check("SL-rooms", "개발자 요청 2026-12-23 방 복제: 지점 4개 등록으로 5칸", closed && five && first && second && separate && refunded && out,
                "등록 전 닫힘=" + closed + " 등록 뒤 5칸=" + five + " 1번 방=" + first + " 2번 방=" + second + " 동물 분리=" + separate
                        + " 막힌 방 환불=" + refunded + " 공통 출구=" + out + " 안내=" + opened);
    }

    private static void register(Ctx c, Bot admin, String id, Location at) {
        c.run(() -> admin.player().teleport(at));
        c.ticks(5);
        c.commandAny(admin, "shkmap set " + id + " " + Ctx.ADMIN_REASON, 5_000, id);
        c.ticks(20);
    }

    private static boolean enters(Ctx c, Bot bot, Location entry) {
        c.commandAny(bot, "도축장 입장 소", 8_000, "입장했");
        return c.await(() -> bot.player().getLocation().distance(entry) < 4 && c.count(bot, TICKET) == 0, 5_000);
    }

    private static long cows(org.bukkit.World world, Bot bot) {
        return world.getLivingEntities().stream().filter(entity -> bot.id.toString()
                .equals(entity.getPersistentDataContainer().get(OWNER, PersistentDataType.STRING))).count();
    }

    static final String KNIFE = "shktown:slaughter_knife";

    static long skinningRows(Ctx c, Bot p) {
        return c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ? AND license_id = 'skinning'",
                p.id.toString());
    }

    private static void peaceful(Ctx c, String kind) {
        var bot = prepare(c, "sl_calm_" + switch (kind) { case "닭" -> "c"; case "돼지" -> "p"; default -> "w"; }, true);
        c.console("shklicense grade " + bot.name + " skinning 1 " + Ctx.ADMIN_REASON);
        c.sleep(1_200);
        c.commandAny(bot, "도축장 입장권구매 추가 5", 8_000, "구매했");
        c.await(() -> c.count(bot, TICKET) == 5, WAIT);
        var world = c.main(() -> bot.player().getWorld());
        var before = c.main(world::getDifficulty);
        c.run(() -> world.setDifficulty(org.bukkit.Difficulty.PEACEFUL));
        try {
            c.commandAny(bot, "도축장 입장 " + kind, 8_000, "입장했");
            boolean entered = c.await(() -> !animalsOf(c, bot).isEmpty(), WAIT);
            var target = animalsOf(c, bot).getFirst();
            c.run(() -> bot.player().teleport(target.getLocation().add(1, 0, 0)));
            double full = health(c, bot);
            ticks(c, bot, 40);
            double untouched = health(c, bot);
            c.run(() -> target.damage(1, bot.player()));
            for (int i = 0; i < 30 && health(c, bot) >= full; i++) {
                ticks(c, bot, 4);
            }
            double struck = health(c, bot);
            c.check("SL-peaceful-" + kind, REFS + " 평화로움: 맞기 전에는 가만히 있고, 맞은 동물이 반격해 가상 체력이 준다",
                    entered && untouched == full && struck < full, "가상 체력 " + full + " → 맞기 전 " + untouched + " → 때린 뒤 " + struck);
        } finally {
            c.run(() -> world.setDifficulty(before));
            c.commandAny(bot, "도축장 나가기", 5_000, "나왔");
            c.await(() -> animalsOf(c, bot).isEmpty(), WAIT);
            c.run(bot::quit);
        }
    }

    private static void ticks(Ctx c, Bot bot, int count) {
        for (int i = 0; i < count; i++) {
            c.run(bot::tick);
            c.ticks(1);
        }
    }

    private static double health(Ctx c, Bot bot) {
        return Double.parseDouble(c.main(() -> me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(
                org.bukkit.Bukkit.getOfflinePlayer(bot.id), "%shktown_health_current%")));
    }

    static Bot prepare(Ctx c, String name, boolean license) {
        var bot = c.join(name);
        c.clearInventory(bot);
        c.setBalance(bot, 5_000_000);
        if (license) {
            c.console("shklicense give " + name + " skinning");
            c.sleep(1_200);
        }
        return bot;
    }

    /** 세션 동물 전체 (종 태그가 있는 살아 있는 몹). */
    static List<LivingEntity> animals(Ctx c) {
        return c.main(() -> Bukkit.getWorlds().getFirst().getLivingEntities().stream()
                .filter(entity -> !(entity instanceof Player) && entity.getScoreboardTags().contains(CHICKEN_TAG))
                .toList());
    }

    /** 이 사람의 세션 동물 (종과 관계없이 주인 표식으로 찾는다). */
    static List<LivingEntity> animalsOf(Ctx c, Bot bot) {
        var id = bot.id.toString();
        return c.main(() -> Bukkit.getWorlds().getFirst().getLivingEntities().stream()
                .filter(entity -> id.equals(entity.getPersistentDataContainer().get(OWNER, PersistentDataType.STRING)))
                .toList());
    }

    /** 플레이어가 도축장 퇴장 위치 근처에 있는가. */
    static boolean exited(Bot bot) {
        var here = bot.player().getLocation();
        return new Location(here.getWorld(), 0, -60, 0).distance(here) < 6;
    }

    static boolean near(double actual, double expected) {
        return Math.abs(actual - expected) < 1.0;
    }
}
