package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.TransitProbe.detail;
import static kr.shkworld.shktown.runtimetests.TransitProbe.ended;
import static kr.shkworld.shktown.runtimetests.TransitProbe.ground;
import static kr.shkworld.shktown.runtimetests.TransitProbe.near;
import static kr.shkworld.shktown.runtimetests.TransitProbe.register;
import static kr.shkworld.shktown.runtimetests.TransitProbe.registerBlock;
import static kr.shkworld.shktown.runtimetests.TransitProbe.registerZone;
import static kr.shkworld.shktown.runtimetests.TransitProbe.reload;
import static kr.shkworld.shktown.runtimetests.TransitProbe.sneak;
import static kr.shkworld.shktown.runtimetests.TransitProbe.stand;
import static kr.shkworld.shktown.runtimetests.TransitProbe.trip;
import static kr.shkworld.shktown.runtimetests.TransitProbe.trips;
import static kr.shkworld.shktown.runtimetests.TransitProbe.useBlock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Interaction;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * 버스 (transit.md 9~10장, 교통 기획서 3장). 배포 기본 transit.yml을 고치지 않고, 개발자가 하는 대로 {@code /shkmap}으로 지점만 등록해
 * 운행시킨다. 남부 순환 가운데 세 곳(시청역 동쪽 → 제작소앞 → 아파트1차·가구점)만 등록하므로 한 바퀴는 15초다.
 *
 * <ul>
 *   <li>BUS-map-set: 등록만으로 재시작 없이 노선이 생긴다. 정류장이 한 곳뿐이면 운행하지 않는다.</li>
 *   <li>BUS-stop-map: 정류장에서 떨어진 벽의 노선도를 우클릭해 노선을 고르고, 안내 글자는 벽 앞에 뜬다. 버스 모델은 나타나지 않는다.</li>
 *   <li>BUS-no-cabin: 객실이 없으면 버스는 서지만 신청할 수 없고 요금도 받지 않는다.</li>
 *   <li>BUS-bell: 신청하면 500원을 한 번 내고, 버스가 서 있을 때 객실로 들어간다. 번호를 붙여 등록한 하차벨 버튼을 우클릭하면 다음 정류장에서 내린다.</li>
 *   <li>BUS-wait: 기다리는 동안 고개를 돌려도 유지되고, 웅크리거나 접속을 끊으면 모두 돌려받는다.</li>
 *   <li>BUS-cancel: 표지판으로 된 노선도를 다시 우클릭하면 예약이 보이고(글 편집 창은 뜨지 않는다), 취소하면 500원을 돌려받는다.</li>
 *   <li>BUS-hub: 벨을 누르지 않으면 기점 두 번째 도착에 경고하고 세 번째에 내린다. 함께 탄 사람은 저마다 센다.</li>
 *   <li>BUS-premium: 정류장 예약은 프리미엄만 된다. 예약 중 벨은 예약을 풀고 하차를 신청하고, 이동 중에 다시 누르면 하차도 취소한다.</li>
 *   <li>BUS-rules: 객실에서는 음식만 쓸 수 있고 공격과 명령어를 막는다.</li>
 *   <li>BUS-combat: 보호구역 안에서는 때릴 수 없고, 밖에서 맞은 직후에는 신청할 수 없다.</li>
 *   <li>BUS-quit: 객실에서 접속을 끊으면 요금은 그대로이고 다음 접속 때 정류장으로 돌아온다.</li>
 *   <li>BUS-faint: 객실에서 기절하면 기절한 채 정류장에 내리고 요금은 그대로다. 그 뒤의 텔레포트는 막힌다.</li>
 *   <li>BUS-left: 운영자가 객실 밖으로 옮기면 돌려주고, 걸어서 나가면 돌려주지 않는다.</li>
 *   <li>BUS-reload: 탑승 중 노선이 바뀌면 정류장에 내려 주고 돌려준다.</li>
 *   <li>BUS-teleport: 순간이동 노선(2섬 임시 버스)은 같은 섬의 정류장을 골라 바로 이동한다.</li>
 * </ul>
 * 한계: 보스바·타이틀·화면과 버스의 모양, 웅크리기 키 입력은 실제 클라이언트에서 본다.
 */
final class BusPhases {
    private static final String REFS = "transit.md 9~10장 (TRANSIT-REQ-050~070, 080~086)";
    private static final long T = 25_000;
    private static final String LINE = "남부 순환";
    private static final String BOARD = "교통 버스 south_loop";
    private static final String TICKET = "shktown:service_inventory_expand_1";
    /** 500원 가운데 절반이 국고로 간다. */
    private static final String PAID = "BUS COMPLETED 500 0 250";
    private static final String CANCELLED = "BUS CANCELLED 500 500 0";
    private static final Pattern ARRIVAL = Pattern.compile("(\\d+)초 뒤 도착");

    private BusPhases() {
    }

    static String run(Ctx c) throws IOException {
        Path locations = TransitProbe.data().resolve("locations.yml");
        Path transit = TransitProbe.data().resolve("transit.yml");
        byte[] locationsBefore = Files.readAllBytes(locations);
        byte[] transitBefore = Files.readAllBytes(transit);
        try {
            scenarios(c, locations, transit);
        } finally {
            Files.write(locations, locationsBefore);
            Files.write(transit, transitBefore);
            c.console("shktown reload locations " + Ctx.ADMIN_REASON);
            c.ticks(20);
        }
        return "stop";
    }

    private static void scenarios(Ctx c, Path locations, Path transit) {
        var world = c.main(() -> Bukkit.getWorlds().getFirst());
        var cityhall = ground(c, world, 400.5, 400.5);
        var workshop = ground(c, world, 440.5, 400.5);
        var furniture = ground(c, world, 480.5, 400.5);
        var cabin = ground(c, world, 400.5, 600.5);
        var bell = ground(c, world, 403.5, 600.5);
        var admin = c.join("bus_admin", "shktown.mapsetup", "shktown.admin", "shktown.transit.admin");
        var rider = c.join("bus_rider");
        c.setBalance(rider, 100_000);

        c.scenario("BUS-map-set", REFS, () -> {
            var first = register(c, admin, "bus_cityhall_east", cityhall);
            stand(c, rider, cityhall);
            var alone = c.commandAny(rider, "교통 목록", 5_000, "갈 수 있는 곳", "근처에서만");
            register(c, admin, "bus_workshop", workshop);
            register(c, admin, "bus_furniture", furniture);
            var lines = c.commandAny(rider, "교통 목록", 5_000, BOARD);
            boolean ok = !Ctx.has(alone, LINE) && Ctx.has(lines, LINE) && (Ctx.has(lines, "초 뒤 도착") || Ctx.has(lines, "정차 중"));
            c.check("BUS-map-set", REFS, ok, "첫 등록 응답=" + first + ", 한 곳만 등록=" + alone + ", 세 곳 등록=" + lines);
        });

        // 실행기가 옛 transit.yml을 치우고 옛 지점이 든 locations.yml을 둔 채로 켰다 (기존 설치 갱신).
        c.scenario("BUS-upgrade", REFS, () -> {
            boolean fresh = Files.readString(transit).equals(TransitProbe.bundled("transit.yml"));
            var saved = Files.readString(locations);
            boolean kept = saved.contains("train_plaza: {world: world, x: 0.5, y: -60, z: 46.5")
                    && saved.contains("train_lumberyard: {world: world, x: 0.5, y: -60, z: 10.5");
            var errors = c.serverLog().lines()
                    .filter(line -> line.contains("ERROR]") && (line.contains("SHKTown") || line.contains("transit"))).limit(3).toList();
            c.check("BUS-upgrade", REFS, fresh && kept && errors.isEmpty(),
                    "새 transit.yml=기본 파일 " + fresh + ", 새 지점 등록 뒤에도 옛 좌표 유지 " + kept + ", 오류 줄 " + errors);
        });

        c.scenario("BUS-no-cabin", REFS, () -> {
            stand(c, rider, cityhall);
            double before = c.balance(rider);
            c.run(rider::take);
            boolean came = clickBoard(c, rider);
            var told = c.commandAny(rider, BOARD, 5_000, "아직 준비 중이라 탈 수 없습니다");
            c.check("BUS-no-cabin", REFS, came && Ctx.has(told, "아직 준비 중") && c.balance(rider) == before
                    && trips(c, rider) == 0, "안내 " + came + ", 신청=" + told + ", " + detail(c, rider, before));
        });

        c.scenario("BUS-stop-map", REFS, () -> {
            // 정류장 지점에서 12블록 떨어진 벽 (정류장은 서쪽)
            var wall = ground(c, world, 412.5, 400.5).add(0, 2, 0);
            c.run(() -> {
                for (int z = -1; z <= 1; z++) {
                    for (int y = -1; y <= 1; y++) {
                        wall.clone().add(0, y, z).getBlock().setType(Material.STONE, false);
                    }
                }
            });
            var top = wall.clone().add(0, 2, 0); // 벽 위에 서서 맨 윗줄 블록을 등록하고 그 블록을 누른다
            var set = registerBlock(c, admin, "bus_cityhall_east_map", top);
            stand(c, rider, cityhall.clone().add(8, 0, 0));
            // 누르면 화면이 열린다. 시험 서버에는 Glyphwork가 없으므로 정류장이 골라졌는지는 글 목록으로 본다
            var before = c.commandAny(rider, "교통 목록", 5_000, BOARD, "근처에서만");
            useBlock(c, rider, top);
            var after = c.commandAny(rider, "교통 목록", 5_000, BOARD, "근처에서만");
            boolean listed = Ctx.has(before, "근처에서만") && Ctx.has(after, LINE);
            boolean text = c.await(() -> rider.player().getNearbyEntities(12, 6, 12).stream()
                    .filter(org.bukkit.entity.TextDisplay.class::isInstance).map(org.bukkit.entity.Entity::getLocation)
                    .anyMatch(at -> Math.abs(at.getX() - (wall.getX() - 0.7)) < 0.05 && Math.abs(at.getZ() - wall.getZ()) < 0.05), T);
            // 버스가 설 만큼 지나는 동안 모델도, 정류장 자리의 누르는 안내도 없다
            boolean model = c.await(() -> cityhall.getNearbyEntities(8, 6, 8).stream()
                    .anyMatch(entity -> entity instanceof Interaction || entity instanceof org.bukkit.entity.ItemDisplay), 15_000);
            c.check("BUS-stop-map", REFS, Ctx.has(set, "이 위치를 쓰는 설정: transit.yml") && listed && text && !model,
                    "등록=" + set + ", 누르기 전 " + before + ", 누른 뒤 " + after + ", 벽 앞 글자 " + text + ", 버스 모델이나 옛 안내 " + model);
        });

        register(c, admin, "bus_interior_south", cabin);
        registerBlock(c, admin, "bus_bell_south", ground(c, world, 406.5, 600.5));
        // 두 번째 하차벨은 바닥에 놓은 버튼이고 2번을 비워 둔 채 3번으로 등록한다. transit.yml은 고치지 않는다.
        c.run(() -> bell.getBlock().setBlockData(Bukkit.createBlockData("minecraft:stone_button[face=floor]"), false));
        var bellSet = registerBlock(c, admin, "bus_bell_south_3", bell);

        c.scenario("BUS-bell", REFS, () -> {
            stand(c, rider, cityhall);
            double before = c.balance(rider);
            // 같은 틱에 두 번 신청해도 한 번만 받는다
            c.run(() -> {
                rider.take();
                rider.player().performCommand(BOARD);
                rider.player().performCommand(BOARD);
            });
            boolean inside = c.await(() -> rider.saw("버스를 탔습니다") && near(rider, cabin), T);
            // 타고 있는 동안 못 쓰는 아이템(휴대폰)을 든 채로 누른다. 우클릭하면 바로 쓰이는 아이템(추가 인벤토리 확장권)으로도
            // 누르는데, 벨을 누르면 금방 내리므로 같은 틱에 이어서 누른다
            boolean phone = WorkbenchPhases.holdFrom(c, rider, "shktown:service_smartphone");
            c.ticks(15);
            boolean kept = c.main(() -> {
                var inventory = rider.player().getInventory();
                var held = inventory.getItemInMainHand();
                rider.useOn(bell.getBlock());
                inventory.setItemInMainHand(Ctx.item(TICKET, 1));
                rider.useOn(bell.getBlock());
                boolean left = inventory.getItemInMainHand().equals(Ctx.item(TICKET, 1)) && !rider.saw("에서 내렸습니다");
                inventory.addItem(held);
                return left;
            });
            boolean quiet = c.main(() -> !rider.saw("음식과 회복 아이템만") && !rider.saw("스마트폰을 쓸 수 없습니다"));
            boolean pressed = c.main(() -> ((org.bukkit.block.data.Powerable) bell.getBlock().getBlockData()).isPowered());
            boolean rang = c.await(() -> rider.saw("하차벨을 눌렀습니다") || rider.saw("에서 내렸습니다"), 5_000);
            boolean alighted = c.await(() -> rider.saw("에서 내렸습니다"), T);
            c.ticks(10);
            boolean there = c.main(() -> near(rider, workshop) || near(rider, cityhall));
            useBlock(c, rider, bell.clone().add(0, 1, 0));
            boolean spent = c.await(() -> c.count(rider, TICKET) == 0, 5_000);
            boolean paid = ended(c, rider, PAID, before, 500) && trips(c, rider) == 1;
            long treasury = TransitProbe.treasury(c, rider);
            c.check("BUS-bell", REFS, inside && phone && kept && spent && pressed && quiet && rang && alighted && there && paid && treasury == 250
                            && Ctx.has(bellSet, "이 위치를 쓰는 설정: transit.yml"),
                    "벨 등록=" + bellSet + ", 객실 " + inside + ", 벨 " + rang + "(버튼 눌림 " + pressed + ", 휴대폰 들고 " + phone + ", 아이템 안내 없음 " + quiet + "), 확장권 타는 동안 남음 " + kept + ", 내린 뒤 쓰임 " + spent + ", 하차 " + alighted + "/" + there + ", " + detail(c, rider, before)
                            + ", 국고 원장 " + treasury);
        });

        c.scenario("BUS-wait", REFS, () -> {
            stand(c, rider, cityhall);
            double before = c.balance(rider);
            boolean far = reserveFar(c, rider);
            c.run(() -> rider.player().setRotation(170, 40));
            c.ticks(30);
            boolean kept = c.main(() -> rider.saw("버스 도착까지") && !rider.saw("취소했습니다")) && before - c.balance(rider) == 500;
            sneak(c, rider);
            boolean sneaked = c.await(() -> rider.saw("버스 대기를 취소했습니다"), 5_000) && ended(c, rider, CANCELLED, before, 0);
            var first = detail(c, rider, before);
            var quitter = c.join("bus_quitter");
            c.setBalance(quitter, 10_000);
            stand(c, quitter, cityhall);
            boolean again = reserveFar(c, quitter);
            c.run(quitter::quit);
            c.ticks(60);
            var back = c.join("bus_quitter");
            boolean returned = ended(c, back, CANCELLED, 10_000, 0) && c.main(() -> near(back, cityhall));
            c.check("BUS-wait", REFS, far && kept && sneaked && again && returned, "예약 " + far + "/" + again + ", 고개를 돌려도 유지 " + kept
                    + ", 웅크려 취소 " + sneaked + " " + first + ", 접속 종료 환불 " + returned + " " + detail(c, back, 10_000));
            c.run(back::quit);
        });

        c.scenario("BUS-cancel", REFS, () -> {
            var sign = ground(c, world, 402.5, 402.5);
            c.run(() -> sign.getBlock().setType(Material.OAK_SIGN, false));
            registerBlock(c, admin, "bus_cityhall_east_map_2", sign);
            stand(c, rider, cityhall);
            double before = c.balance(rider);
            boolean far = reserveFar(c, rider);
            boolean shown = c.main(() -> value(rider, "wait_state").equals("waiting") && value(rider, "wait_fare").equals("500")
                    && Integer.parseInt(value(rider, "wait_eta")) > 0);
            boolean noEdit = c.main(() -> {
                var event = new PlayerInteractEvent(rider.player(), Action.RIGHT_CLICK_BLOCK, null, sign.getBlock(), BlockFace.UP, EquipmentSlot.HAND);
                Bukkit.getPluginManager().callEvent(event);
                return event.useInteractedBlock() == Event.Result.DENY;
            });
            c.run(() -> rider.player().performCommand("교통 버스취소"));
            boolean cancelled = c.await(() -> rider.saw("버스 대기를 취소했습니다"), 5_000) && ended(c, rider, CANCELLED, before, 0);
            boolean none = c.main(() -> value(rider, "wait_state").equals("none"));
            var again = c.commandAny(rider, "교통 버스취소", 5_000, "예약한 버스가 없습니다");
            c.check("BUS-cancel", REFS, far && shown && noEdit && cancelled && none && Ctx.has(again, "예약한 버스가 없습니다"), "예약 " + far
                    + ", 화면 값 " + shown + ", 표지판 편집 막음 " + noEdit + ", 취소 " + cancelled + "/" + none + ", " + detail(c, rider, before));
        });

        c.scenario("BUS-hub", REFS, () -> {
            var other = c.join("bus_other");
            c.setBalance(other, 100_000);
            stand(c, rider, cityhall);
            double before = c.balance(rider);
            boolean inside = board(c, rider, cabin);
            stand(c, other, furniture);
            boolean together = board(c, other, cabin);
            boolean warned = c.await(() -> rider.saw("도착 시 자동으로 하차됩니다"), 60_000);
            boolean first = c.main(() -> !other.saw("에서 내렸습니다") && near(other, cabin) && near(rider, cabin));
            boolean forced = c.await(() -> rider.saw("도착해 자동으로 하차했습니다"), 40_000);
            c.ticks(10);
            boolean there = c.main(() -> near(rider, cityhall));
            c.commandAny(other, "교통 하차", T, "에서 내렸습니다");
            boolean paid = ended(c, rider, PAID, before, 500);
            c.check("BUS-hub", REFS, inside && together && warned && first && forced && there && paid, "객실 " + inside + "/" + together
                    + ", 두 번째 경고 " + warned + "/" + first + ", 세 번째 하차 " + forced + "/" + there + ", " + detail(c, rider, before));
            c.run(other::quit);
        });

        c.scenario("BUS-premium", REFS, () -> {
            stand(c, rider, cityhall);
            boolean inside = board(c, rider, cabin);
            var refused = c.commandAny(rider, "교통 하차 bus_furniture", 5_000, "프리미엄 이용자만");
            c.console("shkpremium give bus_rider 1 " + Ctx.ADMIN_REASON);
            c.ticks(40);
            // 막 출발했을 때 예약 → 벨 → 벨을 한 틱에 한다
            boolean stopped = c.await(() -> {
                boolean seen = rider.saw("[정차 중]");
                rider.take();
                return seen;
            }, T);
            boolean moving = c.await(() -> {
                if (!rider.saw("[운행 중]")) {
                    return false;
                }
                rider.take();
                rider.player().performCommand("교통 하차 bus_furniture");
                rider.player().performCommand("교통 하차");
                rider.player().performCommand("교통 하차");
                return true;
            }, T);
            var toggled = c.main(rider::take).stream().filter(line -> !line.startsWith("[bar]")).toList();
            c.ticks(140); // 다음 정류장을 지나도 내리지 않는다
            boolean stays = c.main(() -> near(rider, cabin));
            c.commandAny(rider, "교통 하차 bus_furniture", 5_000, "하차를 예약했습니다", "에서 내렸습니다");
            boolean alighted = c.await(() -> near(rider, furniture), T);
            c.check("BUS-premium", REFS, inside && Ctx.has(refused, "프리미엄 이용자만") && stopped && moving && Ctx.has(toggled, "하차를 예약했습니다")
                    && Ctx.has(toggled, "하차벨을 눌렀습니다") && Ctx.has(toggled, "하차벨을 껐습니다") && stays && alighted,
                    "객실 " + inside + ", 일반=" + refused + ", 예약·벨·벨=" + toggled + ", 계속 탐 " + stays + ", 예약한 곳 하차 " + alighted);
        });

        c.scenario("BUS-rules", REFS, () -> {
            var other = c.join("bus_target");
            c.setBalance(other, 10_000);
            stand(c, rider, cityhall);
            stand(c, other, cityhall);
            boolean inside = board(c, rider, cabin) & board(c, other, cabin);
            boolean pearl = denied(c, rider, Material.ENDER_PEARL);
            boolean fruit = denied(c, rider, Material.CHORUS_FRUIT);
            boolean bread = denied(c, rider, Material.BREAD);
            boolean spawn = refused(c, rider, "/spawn");
            boolean own = refused(c, rider, "/교통 하차");
            c.ticks(45); // 안내는 2초에 한 번만 보낸다
            c.run(() -> other.player().damage(1, rider.player()));
            boolean attack = c.await(() -> rider.saw("타고 있는 동안에는 공격할 수 없습니다"), 3_000);
            var cells = c.main(() -> rider.player().getLocation());
            c.run(() -> rider.sendMove(0.5, 0));
            c.ticks(10);
            boolean walks = c.main(() -> rider.player().getLocation().distanceSquared(cells) > 0.01 && near(rider, cabin));
            c.commandAny(rider, "교통 하차", T, "에서 내렸습니다");
            c.commandAny(other, "교통 하차", T, "에서 내렸습니다");
            boolean outside = !denied(c, rider, Material.ENDER_PEARL) && !refused(c, rider, "/spawn");
            c.check("BUS-rules", REFS, inside && pearl && fruit && !bread && spawn && !own && attack && walks && outside,
                    "객실 " + inside + ", 막음: 진주 " + pearl + " 후렴과 " + fruit + " 빵 " + bread + " /spawn " + spawn + " /교통 " + own + " 공격 " + attack
                            + ", 걷기 " + walks + ", 내린 뒤에는 막지 않음 " + outside);
            c.run(other::quit);
        });

        c.scenario("BUS-combat", REFS, () -> {
            var victim = c.join("bus_victim");
            c.setBalance(victim, 10_000);
            var zone = registerZone(c, admin, "bus_cityhall_safe", "transit_safe", cityhall.clone().add(-8, -1, -8), cityhall.clone().add(8, 6, 8));
            stand(c, victim, cityhall);
            stand(c, rider, cityhall);
            c.ticks(80);
            c.run(() -> victim.player().damage(1, rider.player()));
            boolean safe = c.await(() -> rider.saw("정류장과 역 안에서는"), 3_000);
            var free = c.commandAny(victim, BOARD, 5_000, "버스 도착까지", "버스를 탔습니다", "전투가 끝난 지");
            sneak(c, victim);
            c.ticks(20);
            if (c.main(() -> near(victim, cabin))) {
                c.commandAny(victim, "교통 하차", T, "에서 내렸습니다");
            }
            stand(c, victim, cityhall.clone().add(0, 0, 20));
            stand(c, rider, cityhall.clone().add(1, 0, 20));
            c.run(() -> victim.player().damage(1, rider.player()));
            stand(c, victim, cityhall);
            var blocked = c.commandAny(victim, BOARD, 5_000, "전투가 끝난 지", "버스 도착까지", "버스를 탔습니다");
            c.check("BUS-combat", REFS, safe && !Ctx.has(free, "전투가 끝난 지") && Ctx.has(blocked, "전투가 끝난 지"),
                    "구역=" + zone + ", 구역 안 공격 막음 " + safe + ", 그 뒤 신청=" + free + ", 밖에서 맞은 뒤 신청=" + blocked);
            c.run(victim::quit);
        });

        c.scenario("BUS-quit", REFS, () -> {
            var bot = c.join("bus_leaver");
            c.setBalance(bot, 10_000);
            stand(c, bot, cityhall);
            boolean inside = board(c, bot, cabin);
            c.run(bot::quit);
            c.ticks(60);
            var again = c.join("bus_leaver");
            boolean back = c.await(() -> near(again, cityhall) || near(again, workshop) || near(again, furniture), 10_000);
            boolean told = c.await(() -> again.saw("접속이 끊겨 밖으로"), 5_000);
            c.run(again::quit);
            c.ticks(20);
            var third = c.join("bus_leaver");
            c.ticks(40);
            boolean once = !c.main(() -> third.saw("접속이 끊겨 밖으로"));
            c.check("BUS-quit", REFS, inside && back && told && once && ended(c, third, PAID, 10_000, 500),
                    "객실 " + inside + ", 재접속 뒤 정류장 " + back + ", 안내 " + told + ", 다시 접속하면 옮기지 않음 " + once + ", "
                            + detail(c, third, 10_000));
            c.run(third::quit);
        });

        c.scenario("BUS-faint", REFS, () -> {
            var bot = c.join("bus_faint");
            c.setBalance(bot, 10_000);
            stand(c, bot, cityhall);
            boolean inside = board(c, bot, cabin);
            c.console("shkvitals set bus_faint health 0");
            boolean told = c.await(() -> bot.saw("탈 수 없는 상태라"), 5_000);
            boolean out = c.main(() -> near(bot, cityhall) || near(bot, workshop) || near(bot, furniture));
            boolean held = c.main(() -> !bot.player().teleport(cabin));
            c.check("BUS-faint", REFS, inside && told && out && held && ended(c, bot, PAID, 10_000, 500), "객실 " + inside + ", 안내 " + told + ", 정류장 "
                    + out + ", 기절한 채라 그 뒤 텔레포트는 막힘 " + held + ", " + detail(c, bot, 10_000));
            c.run(bot::quit);
        });

        c.scenario("BUS-left", REFS, () -> {
            var bot = c.join("bus_left");
            c.setBalance(bot, 10_000);
            stand(c, bot, cityhall);
            boolean inside = board(c, bot, cabin);
            var away = cabin.clone().add(0, 0, 60);
            stand(c, bot, away);
            boolean refunded = ended(c, bot, "BUS FAILED 500 500 0", 10_000, 0) && c.main(() -> near(bot, away));
            var moved = detail(c, bot, 10_000);
            TransitProbe.edit(c, "cabin-radius: 24", "cabin-radius: 4");
            stand(c, bot, cityhall);
            boolean again = board(c, bot, cabin);
            c.run(() -> bot.sendMove(0, 6)); // 봇은 이동 패킷을 잇달아 보내도 자리가 쌓이지 않는다
            double walked = c.main(() -> bot.player().getLocation().distance(cabin));
            boolean kept = ended(c, bot, PAID, 10_000, 500) && c.main(() -> bot.saw("버스에서 내렸습니다"));
            c.check("BUS-left", REFS, inside && refunded && again && kept, "객실 " + inside + "/" + again + ", 옮겨지면 환불 " + refunded + " " + moved
                    + ", 걸어서 " + walked + "블록 나가면 정산 " + kept + " " + detail(c, bot, 10_000));
            TransitProbe.edit(c, "cabin-radius: 4", "cabin-radius: 24");
            c.run(bot::quit);
        });

        c.scenario("BUS-reload", REFS, () -> {
            var bot = c.join("bus_reload");
            c.setBalance(bot, 10_000);
            stand(c, bot, cityhall);
            boolean inside = board(c, bot, cabin);
            c.console("shktown reload locations " + Ctx.ADMIN_REASON);
            c.ticks(20);
            boolean keeps = c.main(() -> near(bot, cabin) && !bot.saw("노선이 바뀌어"));
            register(c, admin, "bus_police", ground(c, world, 520.5, 400.5));
            boolean told = c.await(() -> bot.saw("노선이 바뀌어"), 5_000);
            boolean stop = c.main(() -> near(bot, cityhall) || near(bot, workshop) || near(bot, furniture));
            boolean refunded = ended(c, bot, "BUS FAILED 500 500 0", 10_000, 0);
            c.check("BUS-reload", REFS, inside && keeps && told && stop && refunded,
                    "객실 " + inside + ", 같은 설정 리로드는 계속 탐 " + keeps + ", 노선 변경 안내 " + told + ", 정류장 하차 " + stop + ", "
                            + detail(c, bot, 10_000));
            c.run(bot::quit);
        });

        c.scenario("BUS-admin", REFS, () -> {
            var history = c.commandAny(admin, "shktransit history bus_rider", 5_000, "교통 이용 기록");
            c.ticks(5);
            history.addAll(c.main(admin::take));
            var totals = c.commandAny(admin, "shktransit totals", 5_000, "모두: 요금");
            c.check("BUS-admin", REFS, Ctx.has(history, "bus_cityhall_east") && Ctx.has(history, "번호 ") && Ctx.has(totals, "버스 완료")
                    && Ctx.has(totals, "버스 취소"), "이력=" + history + ", 합계=" + totals);
        });

        c.scenario("BUS-teleport", REFS, () -> {
            var a = ground(c, world, 400.5, 700.5);
            var b = ground(c, world, 460.5, 700.5);
            register(c, admin, "island2_a", a);
            register(c, admin, "island2_b", b);
            var shipped = Files.readString(transit);
            var opened = shipped.replaceFirst("(mode: teleport\\R\\s+enabled: )false([^\\n]*\\R\\s+stops:)(\\R\\s+- \\{.*})+",
                    "$1true$2 [island2_a, island2_b]");
            Files.writeString(transit, opened);
            reload(c);
            var bot = c.join("bus_island2");
            c.setBalance(bot, 10_000);
            stand(c, bot, a);
            boolean stands = clickBoard(c, bot);
            var refused = c.commandAny(bot, "교통 이용 bus_cityhall_east", 5_000, "없습니다", "갈 수 없습니다", "도착했습니다");
            var arrived = c.commandAny(bot, "교통 이용 island2_b", 5_000, "도착했습니다");
            boolean there = c.main(() -> near(bot, b));
            c.ticks(20);
            c.check("BUS-teleport", REFS, !opened.equals(shipped) && stands && !Ctx.has(refused, "도착했습니다") && there
                    && 10_000 - c.balance(bot) == 500, "안내 " + stands + ", 1섬 정류장=" + refused + ", 이동=" + arrived + "/" + there
                            + ", 기록 [" + trip(c, bot) + "], 낸 돈 " + (10_000 - c.balance(bot)));
            c.run(bot::quit);
        });
        c.run(admin::quit);
    }

    private static String value(Bot bot, String key) {
        return me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(bot.player(), "%shktown_transit_" + key + "%");
    }

    /** 신청하고 버스가 설 때까지 기다려 객실에 들어갔는지 본다. */
    static boolean board(Ctx c, Bot bot, Location cabin) {
        c.run(() -> {
            bot.take();
            bot.player().performCommand(BOARD);
        });
        return c.await(() -> bot.saw("버스를 탔습니다") && near(bot, cabin), T);
    }

    /** 버스가 오려면 5초 넘게 남았을 때 신청한다. */
    private static boolean reserveFar(Ctx c, Bot bot) {
        boolean asked = c.await(() -> {
            bot.take();
            bot.player().performCommand("교통 목록");
            return bot.messages.stream().map(ARRIVAL::matcher).anyMatch(found -> found.find() && Integer.parseInt(found.group(1)) >= 6)
                    && bot.player().performCommand(BOARD);
        }, T);
        return asked && c.await(() -> bot.saw("버스 도착까지"), 3_000);
    }

    private static boolean denied(Ctx c, Bot bot, Material material) {
        return c.main(() -> {
            var event = new PlayerInteractEvent(bot.player(), Action.RIGHT_CLICK_AIR, new ItemStack(material), null, BlockFace.SELF, EquipmentSlot.HAND);
            Bukkit.getPluginManager().callEvent(event);
            return event.useItemInHand() == Event.Result.DENY;
        });
    }

    private static boolean refused(Ctx c, Bot bot, String command) {
        return c.main(() -> {
            var event = new PlayerCommandPreprocessEvent(bot.player(), command, new java.util.HashSet<>());
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    /** 노선도를 등록하지 않은 정류장의 안내 글자(우클릭 폭 1.6)를 우클릭한다. */
    private static boolean clickBoard(Ctx c, Bot bot) {
        return c.await(() -> bot.player().getNearbyEntities(12, 6, 12).stream()
                .filter(entity -> entity instanceof Interaction click && Math.abs(click.getInteractionWidth() - 1.6F) < 0.01)
                .findFirst().map(entity -> {
                    Bukkit.getPluginManager().callEvent(new PlayerInteractEntityEvent(bot.player(), entity, EquipmentSlot.HAND));
                    return true;
                }).orElse(false), T);
    }
}
