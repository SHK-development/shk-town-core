package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.Phases.T;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * 상대 프로필 창 (player-profile.md PROFILE-REQ-001~009). 실제 AxTrade를 함께 켠다.
 *
 * <ul>
 *   <li>PROF-open: 웅크리고 우클릭하면 열리고 입은 것이 보이며 꺼낼 수 없다. 서서 누르거나 수갑을 들었으면 열리지 않는다.</li>
 *   <li>PROF-range: 3블록보다 먼 사람도 5블록까지 열리고, 늘린 거리로는 때릴 수 없다.</li>
 *   <li>PROF-contact·PROF-transfer·PROF-trade: 단추 셋. 이름으로 거래를 신청하는 명령은 막히고 수락은 된다.</li>
 *   <li>PROF-gone: 상대가 멀어지거나 나가면 이유가 제목에 보인다.</li>
 * </ul>
 */
final class ProfilePhases {
    private static final String REFS = "player-profile.md PROFILE-REQ-001~009";
    private static final String PHONE = "shktown:service_smartphone";
    private static final String TICKET = "shktown:service_inventory_expand_1";
    private static final String SEER = "profseer";
    private static final String OTHER = "profother";

    private static Location floor;

    private ProfilePhases() {}

    static String run(Ctx c) {
        floor = new Location(Bukkit.getWorlds().getFirst(), 700.5, -50, 700.5);
        c.run(() -> {
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 14; z++) {
                    floor.clone().add(x, -1, z).getBlock().setType(Material.STONE);
                }
            }
        });
        var seer = EquipmentPhases.join(c, SEER);
        var other = EquipmentPhases.join(c, OTHER);
        for (var bot : List.of(seer, other)) {
            c.run(() -> bot.player().setGameMode(GameMode.SURVIVAL));
        }
        c.sleep(3_200); // 접속 직후 무적과 휴대폰 지급
        open(c, seer, other);
        range(c, seer, other);
        phone(c, seer, other);
        behind(c, seer, other);
        contact(c, seer, other);
        transfer(c, seer, other);
        transferAmount(c, seer, other);
        trade(c, seer, other);
        gone(c, seer, other);
        rejoined(c, seer, EquipmentPhases.join(c, OTHER));
        return "stop";
    }

    private static void stand(Ctx c, Bot bot, double z, float yaw) {
        c.run(() -> {
            var at = floor.clone().add(0, 0, z);
            at.setYaw(yaw);
            at.setPitch(0);
            bot.player().teleport(at);
            bot.acknowledgeTeleport();
        });
        c.ticks(3);
    }

    /** 두 사람을 마주 세우고 손을 비운다. */
    private static void face(Ctx c, Bot seer, Bot other, double distance) {
        c.run(() -> seer.player().closeInventory());
        c.clearInventory(seer);
        c.run(() -> seer.player().getInventory().setHeldItemSlot(0));
        stand(c, seer, 0, 0);
        stand(c, other, distance, 180);
    }

    private static void sneak(Ctx c, Bot bot, boolean down) {
        c.run(() -> {
            bot.player().setSneaking(down);
            Bukkit.getPluginManager().callEvent(new PlayerToggleSneakEvent(bot.player(), down));
        });
    }

    private static void clickPerson(Ctx c, Bot seer, Bot other) {
        c.run(() -> Bukkit.getPluginManager().callEvent(
                new PlayerInteractEntityEvent(seer.player(), other.player(), EquipmentSlot.HAND)));
        c.ticks(3);
    }

    private static String title(Ctx c, Bot bot) {
        return c.main(() -> EquipmentPhases.titleNow(bot));
    }

    private static boolean titled(Ctx c, Bot bot, String text) {
        return c.await(() -> EquipmentPhases.titleNow(bot).contains(text), T);
    }

    private static String press(Ctx c, Bot seer, int cell, String expect) {
        EquipmentPhases.click(c, seer, cell, ClickType.LEFT);
        titled(c, seer, expect);
        return title(c, seer);
    }

    private static String name(Ctx c, Bot seer, int cell) {
        return c.main(() -> {
            var item = seer.player().getOpenInventory().getTopInventory().getItem(cell);
            return item == null ? "없음" : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(item.effectiveName());
        });
    }

    private static Material type(Ctx c, Bot seer, int cell) {
        return c.main(() -> {
            var item = seer.player().getOpenInventory().getTopInventory().getItem(cell);
            return item == null ? Material.AIR : item.getType();
        });
    }

    private static void open(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-open", REFS, () -> {
            face(c, seer, other, 2);
            c.run(() -> other.player().getInventory().setHelmet(new ItemStack(Material.IRON_HELMET)));
            c.ticks(3);
            sneak(c, seer, false);
            clickPerson(c, seer, other);
            var standing = title(c, seer);
            sneak(c, seer, true);
            c.run(() -> seer.player().getInventory().setItem(0, Ctx.item("shktown:police_handcuff", 1)));
            clickPerson(c, seer, other);
            var cuffs = title(c, seer);
            c.clearInventory(seer);
            clickPerson(c, seer, other);
            var opened = title(c, seer);
            var head = type(c, seer, 4);
            var helmet = type(c, seer, 11);
            boolean kept = EquipmentPhases.click(c, seer, 11, ClickType.LEFT) && EquipmentPhases.click(c, seer, 11, ClickType.SHIFT_LEFT);
            c.ticks(3);
            boolean still = c.main(() -> other.player().getInventory().getHelmet() != null
                    && !seer.player().getInventory().contains(Material.IRON_HELMET));
            c.check("PROF-open", REFS, !standing.contains(OTHER) && !cuffs.contains(OTHER) && opened.contains(OTHER)
                            && head == Material.PLAYER_HEAD && helmet == Material.IRON_HELMET && kept && still,
                    "서서 '" + standing + "', 수갑 '" + cuffs + "', 웅크리고 '" + opened + "', 4번 " + head + ", 11번 " + helmet
                            + ", 꺼낼 수 없음 " + (kept && still) + ", 단추 " + name(c, seer, 46) + "/" + name(c, seer, 49) + "/" + name(c, seer, 52));
        });
    }

    private static double reach(Ctx c, Bot bot) {
        return c.main(() -> bot.player().getAttribute(Attribute.ENTITY_INTERACTION_RANGE).getValue());
    }

    private static boolean attackRefused(Ctx c, Bot seer, Bot other) {
        return c.main(() -> {
            var event = new PrePlayerAttackEntityEvent(seer.player(), other.player(), true);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    private static String openWithItem(Ctx c, Bot seer, Bot other, double distance) {
        face(c, seer, other, distance);
        c.run(() -> seer.player().getInventory().setItem(0, new ItemStack(Material.STICK)));
        c.run(seer::startUsingMainHand);
        c.ticks(2);
        c.run(seer::stopUsing);
        c.ticks(3);
        return title(c, seer);
    }

    private static void range(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-range", REFS, () -> {
            face(c, seer, other, 4.5);
            sneak(c, seer, false);
            double normal = reach(c, seer);
            sneak(c, seer, true);
            double longer = reach(c, seer);
            boolean far = attackRefused(c, seer, other);
            clickPerson(c, seer, other);
            var empty = title(c, seer);
            face(c, seer, other, 2.5);
            sneak(c, seer, true);
            boolean near = attackRefused(c, seer, other);
            var item = openWithItem(c, seer, other, 4.5);
            var beyond = openWithItem(c, seer, other, 6);
            sneak(c, seer, false);
            double back = reach(c, seer);
            c.check("PROF-range", REFS, normal == 3 && longer == 5 && back == 3 && far && !near && empty.contains(OTHER)
                            && item.contains(OTHER) && !beyond.contains(OTHER),
                    "누르는 거리 " + normal + "→" + longer + "→" + back + ", 4.5블록 때리기 막힘 " + far + ", 2.5블록 막힘 " + near
                            + ", 빈손 '" + empty + "', 막대기 '" + item + "', 6블록 '" + beyond + "'");
        });
    }

    /**
     * 물건을 든 채 가까운 사람을 누르면 클라이언트는 사람을 누른 신호 바로 뒤에 물건을 쓴 신호도 보낸다. 먼 사람이면 뒤의 것만 온다.
     */
    private static String pressWith(Ctx c, Bot seer, Bot other, String item, double distance) {
        face(c, seer, other, distance);
        c.run(() -> seer.player().getInventory().setItem(0, Ctx.item(item, 1)));
        c.run(() -> {
            seer.take();
            if (distance < 3) {
                Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(seer.player(), other.player(), EquipmentSlot.HAND));
            }
            seer.useMainHand();
        });
        c.ticks(5);
        return title(c, seer);
    }

    private static void phone(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-phone", REFS, () -> {
            var opened = new java.util.ArrayList<String>();
            var opener = Bukkit.getPluginCommand("shkui");
            var original = opener.getExecutor();
            c.run(() -> opener.setExecutor((sender, command, label, args) -> opened.add(String.join(" ", args))));
            sneak(c, seer, true);
            var near = pressWith(c, seer, other, PHONE, 2);
            var far = pressWith(c, seer, other, PHONE, 4.5);
            var both = List.copyOf(opened);
            pressWith(c, seer, other, PHONE, 8);
            var alone = List.copyOf(opened);
            var used = pressWith(c, seer, other, TICKET, 2);
            boolean kept = c.count(seer, TICKET) == 1;
            var usedFar = pressWith(c, seer, other, TICKET, 4.5);
            boolean keptFar = c.count(seer, TICKET) == 1;
            pressWith(c, seer, other, TICKET, 8);
            boolean spent = c.await(() -> Ctx.count(seer.player(), TICKET) == 0, 5_000);
            c.run(() -> opener.setExecutor(original));
            c.check("PROF-phone", REFS, near.contains(OTHER) && far.contains(OTHER) && both.isEmpty() && alone.size() == 1
                            && used.contains(OTHER) && kept && usedFar.contains(OTHER) && keptFar && spent,
                    "휴대폰을 들고 2블록 '" + near + "', 4.5블록 '" + far + "', 그때 열린 폰 " + both + ", 사람이 없을 때 " + alone
                            + ", 확장권을 들고 '" + used + "' 남음 " + kept + ", 4.5블록 '" + usedFar + "' 남음 " + keptFar + ", 사람이 없으면 쓰임 " + spent);
        });
    }

    /** 사람 뒤에 작업대, 도마, 자판기가 있어도 프로필만 한 번 열린다. 블록 좌표는 run.ps1의 profile 단계가 등록한다. */
    private static void behind(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-behind", REFS, () -> {
            var opens = new java.util.ArrayList<String>();
            var counter = new org.bukkit.event.Listener() { };
            c.run(() -> Bukkit.getPluginManager().registerEvent(org.bukkit.event.inventory.InventoryOpenEvent.class, counter,
                    org.bukkit.event.EventPriority.MONITOR, (listener, event) -> opens.add("열림"), c.plugin));
            var wrong = new java.util.ArrayList<String>();
            sneak(c, seer, true);
            for (var place : java.util.Map.of("작업대", 3, "도마", 7, "자판기", 5).entrySet()) {
                for (var item : java.util.Arrays.asList(PHONE, TICKET, WorkbenchPhases.WOOD_CERT, WorkbenchPhases.LOG_E,
                        "minecraft:iron_pickaxe", null)) {
                    face(c, seer, other, 3.5);
                    c.run(() -> seer.player().getInventory().setItem(0, item == null ? null
                            : item.startsWith("minecraft:") ? new ItemStack(Material.IRON_PICKAXE) : Ctx.item(item, 1)));
                    opens.clear();
                    c.run(() -> {
                        seer.take();
                        seer.useOn(Bukkit.getWorlds().getFirst().getBlockAt(3, -60, place.getValue()));
                        seer.useMainHand();
                    });
                    c.ticks(5);
                    var title = title(c, seer);
                    var lines = c.main(seer::take);
                    boolean kept = item == null || c.main(() -> !seer.player().getInventory().getItemInMainHand().isEmpty());
                    if (!title.contains(OTHER) || opens.size() != 1 || Ctx.has(lines, "락픽") || !kept) {
                        wrong.add(place.getKey() + " " + item + ": '" + title + "' 열린 수 " + opens.size() + " 남음 " + kept + " " + lines);
                    }
                }
            }
            face(c, seer, other, 8);
            c.run(() -> {
                seer.take();
                seer.useOn(Bukkit.getWorlds().getFirst().getBlockAt(3, -60, 5));
            });
            c.ticks(5);
            boolean vending = Ctx.has(c.main(seer::take), "락픽");
            // 웅크리고 누른 작업대와 도마는 그 블록의 원래 동작을 막는다. 등록되지 않은 블록이면 막히지 않는다.
            var blocks = new java.util.ArrayList<String>();
            c.run(() -> Bukkit.getPluginManager().registerEvent(org.bukkit.event.player.PlayerInteractEvent.class, counter,
                    org.bukkit.event.EventPriority.MONITOR, (listener, event) -> blocks.add(
                            ((org.bukkit.event.player.PlayerInteractEvent) event).useInteractedBlock().name()), c.plugin));
            for (int z : new int[] {3, 7, 9}) {
                c.run(() -> seer.useOn(Bukkit.getWorlds().getFirst().getBlockAt(3, -60, z)));
                c.ticks(5);
            }
            sneak(c, seer, false);
            c.run(() -> org.bukkit.event.HandlerList.unregisterAll(counter));
            c.run(() -> seer.player().closeInventory());
            c.check("PROF-behind", REFS, wrong.isEmpty() && vending && blocks.equals(List.of("DENY", "DENY", "ALLOW")),
                    "작업대, 도마, 자판기 앞의 사람을 3.5블록에서 누르면 프로필만 한 번 열린다. 잘못된 것 " + wrong
                            + " / 사람이 없으면 자판기 반응 " + vending + ", 작업대, 도마, 등록하지 않은 블록 " + blocks);
        });
    }

    private static void openNear(Ctx c, Bot seer, Bot other) {
        face(c, seer, other, 2);
        sneak(c, seer, true);
        clickPerson(c, seer, other);
    }

    private static void contact(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-contact", REFS, () -> {
            openNear(c, seer, other);
            var before = name(c, seer, 52);
            var added = press(c, seer, 51, "연락처에 추가했습니다");
            var after = name(c, seer, 52);
            openNear(c, seer, other);
            boolean known = c.await(() -> {
                var item = seer.player().getOpenInventory().getTopInventory().getItem(52);
                return item != null && net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(item.effectiveName()).equals("연락처에 있습니다");
            }, T);
            var again = press(c, seer, 53, "이미 연락처에 있습니다");
            c.check("PROF-contact", REFS, before.equals("연락처 추가") && added.contains("추가했습니다") && after.equals("연락처에 있습니다")
                    && known && again.contains("이미"), before + " → " + added + " / " + after + ", 다시 열면 " + known + ", 다시 누르면 " + again);
        });
    }

    private static void transfer(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-transfer", REFS, () -> {
            // 화면을 여는 명령은 Glyphwork가 있을 때만 동작한다. 격리 서버에는 없으므로 받은 명령만 적어 둔다
            var opened = new java.util.ArrayList<String>();
            var opener = Bukkit.getPluginCommand("shkui");
            var original = opener.getExecutor();
            c.run(() -> opener.setExecutor((sender, command, label, args) -> opened.add(String.join(" ", args))));
            openNear(c, seer, other);
            EquipmentPhases.click(c, seer, 48, ClickType.LEFT);
            boolean closed = c.await(() -> !EquipmentPhases.titleNow(seer).contains(OTHER), T);
            var target = c.main(() -> me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(seer.player(), "%shktown_bank_target%"));
            c.run(() -> opener.setExecutor(original));
            c.check("PROF-transfer", REFS, closed && target.equals(OTHER) && opened.equals(List.of("open shk-transfer " + SEER)),
                    "연 화면 " + opened + ", 창 닫힘 " + closed + ", 받는 사람 '" + target + "', 제목 '"
                    + title(c, seer) + "'");
        });
    }

    /** 금액을 띄어 적어도 적은 그대로만 나가고, 뜻이 분명하지 않은 금액은 앞의 확인까지 지운다. */
    private static void transferAmount(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-transfer-amount", "송금 금액 띄어쓰기 (PM 2026-12-24)", () -> {
            var wrong = new java.util.ArrayList<String>();
            for (var text : List.of("5000 원", "5,000 원", "5 000", "5000원")) {
                c.setBalance(seer, 100_000);
                c.setBalance(other, 0);
                c.commandAny(seer, "송금 " + OTHER + " " + text, T, "5,000원", "적어 주세요");
                boolean before = c.balance(other) == 0;
                c.command(seer, "송금 확인", null, 300);
                c.await(() -> c.balance(other) > 0, T);
                if (!before || c.balance(other) != 5_000 || c.balance(seer) != 95_000) {
                    wrong.add(text + " → " + c.balance(seer) + "/" + c.balance(other));
                }
                c.sleep(1_000);
            }
            for (var text : List.of("5 0", "50,00", "5만", "0", "-5000", "5000 5000")) {
                c.setBalance(seer, 100_000);
                c.setBalance(other, 0);
                c.commandAny(seer, "송금 " + OTHER + " 7000", T, "7,000원");
                var said = c.commandAny(seer, "송금 " + OTHER + " " + text, T, "숫자로 적어 주세요");
                c.command(seer, "송금 확인", null, 300);
                c.sleep(1_500);
                if (!Ctx.has(said, "숫자로 적어 주세요") || c.balance(other) != 0 || c.balance(seer) != 100_000) {
                    wrong.add(text + " → " + c.balance(seer) + "/" + c.balance(other) + " " + said);
                }
            }
            c.check("PROF-transfer-amount", "띄어 쓴 5,000원은 5,000원만, 잘못 적은 금액은 확인해도 나가지 않음", wrong.isEmpty(), "어긋난 것=" + wrong);
        });
    }

    private static void trade(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-trade", REFS, () -> {
            openNear(c, seer, other);
            c.run(other::take);
            var sent = press(c, seer, 45, "거래를 신청했습니다");
            var told = c.main(other::take);
            var asked = told.stream().filter(line -> line.contains("거래를 신청했습니다")).toList();
            c.check("PROF-trade-oneline", "프리알파 재검증 34: 거래 신청은 한 줄이고 그 줄에 수락과 거절이 있다", asked.size() == 1
                    && asked.getFirst().contains("[수락]") && asked.getFirst().contains("[거절]") && !asked.getFirst().contains("\n"), "받은 글=" + told);
            var twice = press(c, seer, 46, "지금은 거래할 수 없습니다");
            c.run(() -> seer.player().closeInventory());
            boolean byName = typed(c, seer, "/trade " + OTHER);
            boolean accept = typed(c, other, "/trade accept " + SEER);
            c.run(() -> other.player().performCommand("trade accept " + SEER));
            boolean trading = c.await(() -> seer.player().getOpenInventory().getTopInventory().getSize() == 54
                    && other.player().getOpenInventory().getTopInventory().getSize() == 54, T);
            c.check("PROF-trade", REFS, sent.contains("거래를 신청했습니다") && twice.contains("지금은 거래할 수 없습니다") && byName && !accept
                    && trading, sent + ", 상대 안내 " + told + ", 두 번째 " + twice + ", 이름 명령 막힘 " + byName + ", 수락 막힘 " + accept
                    + ", 거래 창 " + trading + " '" + title(c, seer) + "'");

            // 거래 불가 아이템은 Shift+클릭으로도 거래 창에 올라가지 않는다. 일반 아이템은 올라간다 (프리알파 35번)
            var plain = shiftIntoTrade(c, seer, new ItemStack(org.bukkit.Material.OAK_LOG, 3));
            var bound = shiftIntoTrade(c, seer, kr.shkworld.shktown.service.item.Untradable.mark(new ItemStack(org.bukkit.Material.CLOCK)));
            c.check("PROF-trade-untradable", "프리알파 35번", plain.equals("칸 0 창 3") && bound.equals("칸 1 창 0"),
                    "일반: " + plain + ", 거래 불가: " + bound);
            c.run(() -> seer.player().closeInventory());
            c.ticks(5);
            summary(c, seer, other);
        });
    }

    /** 원목 34개를 20개와 14개로 나눠 올려 거래를 끝낸다. 요약은 한국어로 한 번에 합쳐 나온다. */
    private static void summary(Ctx c, Bot seer, Bot other) {
        var log = "shktown:log_e";
        c.sleep(1_500);
        c.clearInventory(seer);
        c.clearInventory(other);
        openNear(c, seer, other);
        press(c, seer, 45, "거래를 신청했습니다");
        c.run(() -> seer.player().closeInventory());
        c.run(() -> other.player().performCommand("trade accept " + SEER));
        c.await(() -> other.player().getOpenInventory().getTopInventory().getSize() == 54, T);
        var twenty = shiftIntoTrade(c, seer, Ctx.item(log, 20));
        var fourteen = shiftIntoTrade(c, seer, Ctx.item(log, 14));
        c.run(seer::take);
        c.run(other::take);
        EquipmentPhases.click(c, seer, 0, ClickType.LEFT);
        c.ticks(10);
        EquipmentPhases.click(c, other, 0, ClickType.LEFT);
        boolean done = c.await(() -> Ctx.count(other.player(), log) == 34, 15_000);
        c.ticks(20);
        var gave = c.main(seer::take);
        var got = c.main(other::take);
        c.check("PROF-trade-summary", "프리알파 재검증 38: 나눠 올린 원목 34개가 한 번에 한국어로 나온다", done && c.count(seer, log) == 0
                && got.stream().filter(line -> line.contains("34개")).count() == 1 && gave.stream().filter(line -> line.contains("34개")).count() == 1
                && java.util.stream.Stream.concat(gave.stream(), got.stream()).noneMatch(line -> line.contains("20개") || line.contains("14개")
                || line.contains("Oak") || line.contains("Log")), "올림=" + twenty + " / " + fourteen + " 끝남=" + done + " 준 사람=" + gave + " 받은 사람=" + got);
    }

    /** 다시 접속한 뒤 연락처에 있는 사람의 프로필을 열면, 처음 보이는 순간부터 "연락처에 있습니다"다. */
    private static void rejoined(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-contact-rejoin", "프리알파 재검증 21", () -> {
            c.run(seer::quit);
            c.sleep(1_500);
            var back = EquipmentPhases.join(c, SEER);
            c.run(() -> back.player().setGameMode(GameMode.SURVIVAL));
            c.sleep(3_200);
            c.run(() -> back.player().closeInventory());
            c.run(() -> back.player().getInventory().setHeldItemSlot(0));
            stand(c, back, 0, 0);
            stand(c, other, 2, 180);
            sneak(c, back, true);
            var seen = new java.util.LinkedHashSet<String>();
            c.run(() -> Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(back.player(), other.player(), EquipmentSlot.HAND)));
            for (int i = 0; i < 40; i++) {
                if (title(c, back).contains(OTHER)) {
                    seen.add(name(c, back, 52));
                }
                c.ticks(1);
            }
            c.check("PROF-contact-rejoin", "프리알파 재검증 21", seen.equals(java.util.Set.of("연락처에 있습니다")), "2초 동안 보인 단추=" + seen);
            c.run(back::quit);
        });
    }

    /** 가방 9번 칸에 두고 Shift+클릭한 뒤 그 칸과 거래 창에 남은 수. */
    private static String shiftIntoTrade(Ctx c, Bot bot, ItemStack item) {
        return c.main(() -> {
            var view = bot.player().getOpenInventory();
            int raw = view.getTopInventory().getSize(); // 가방의 첫 칸(9번)
            bot.player().getInventory().setItem(9, item.clone());
            Bukkit.getPluginManager().callEvent(new org.bukkit.event.inventory.InventoryClickEvent(view,
                    org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER, raw, ClickType.SHIFT_LEFT,
                    org.bukkit.event.inventory.InventoryAction.MOVE_TO_OTHER_INVENTORY));
            var left = bot.player().getInventory().getItem(9);
            int up = java.util.Arrays.stream(view.getTopInventory().getContents())
                    .filter(other -> other != null && other.getType() == item.getType()).mapToInt(ItemStack::getAmount).sum();
            return "칸 " + (left == null ? 0 : left.getAmount()) + " 창 " + up;
        });
    }

    /** 채팅창에 명령을 쳤을 때 막히는가. */
    private static boolean typed(Ctx c, Bot bot, String line) {
        return c.main(() -> {
            var event = new PlayerCommandPreprocessEvent(bot.player(), line);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    private static void gone(Ctx c, Bot seer, Bot other) {
        c.scenario("PROF-gone", REFS, () -> {
            openNear(c, seer, other);
            stand(c, other, 8, 180);
            var far = press(c, seer, 45, "너무 멀리");
            stand(c, other, 2, 180);
            c.run(other::quit);
            c.sleep(1_000);
            var quit = press(c, seer, 48, "종료했습니다");
            c.check("PROF-gone", REFS, far.contains("상대가 너무 멀리 있습니다") && quit.contains("상대가 접속을 종료했습니다"), far + " / " + quit);
        });
    }
}
