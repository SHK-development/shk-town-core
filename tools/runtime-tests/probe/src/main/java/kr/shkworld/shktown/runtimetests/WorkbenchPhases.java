package kr.shkworld.shktown.runtimetests;

import cn.superiormc.ultimateshop.managers.CacheManager;
import cn.superiormc.ultimateshop.managers.ConfigManager;
import cn.superiormc.ultimateshop.methods.Product.SellProductMethod;
import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static kr.shkworld.shktown.runtimetests.Phases.T;

/**
 * S16 공통 작업대·목공·제련·전문 라이센스 (docs/specs/living/workbench.md). 샌드박스 설정: 생산 주기 1초(실행기가 씀),
 * 목재 가공대 위치 {@code world,3,-60,3}, PlaceholderAPI·SHKShopStock·목재 상점(고정가, 재고 최대 3) 포함.
 *
 * <ul>
 *   <li>{@code workbench}: 기동·placeholder 등록, 구매·장착·중복 자격증·타인 자격증·슬롯 부족·해제·재취득, 작업대 등급 제한,
 *       반복 생산·재료 부족·공간 부족·GUI 닫기·퇴장·거리 이탈 중단, GUI 반출 차단, 블록 우클릭 열기, 제련, 외부 UI 연동,
 *       S14.5·S15 placeholder 유지, UltimateShop 5.4.0 + 재고 상한, 자격 부족 보기 전용, 생산 중 화면 전환,
 *       레시피 페이지, 즐겨찾기·최근 사용.</li>
 *   <li>{@code workbench-crash}: 저장 직후 생산을 돌리다 저장 없이 강제 종료.</li>
 *   <li>{@code after-workbench-crash}: 재접속 인벤토리와 DB 경험치 비교 (복제·유실 여부).</li>
 * </ul>
 * 가짜 플레이어는 실제 클라이언트가 아니므로 GUI 화면 표시·실제 클릭 패킷은 검증하지 않는다 (Bukkit 이벤트로 모사).
 */
final class WorkbenchPhases {
    private WorkbenchPhases() {}

    static final String REFS = "S16 workbench.md";
    static final String LOG_E = "shktown:log_e";
    static final String LOG_D = "shktown:log_d";
    static final String LUMBER_E = "shktown:woodworking_lumber_e";
    static final String WOOD_CERT = "shktown:woodworking_license";
    static final String SMELT_CERT = "shktown:smelting_license";
    static final String COAL = "shktown:mining_coal";
    static final String COPPER_ORE = "shktown:mining_copper_ore";
    static final String COPPER = "shktown:smelting_copper_ingot";
    static final int BX = 3, BY = -60, BZ = 3;
    static final String CRASH_FILE = "wb-crash.properties";

    static String run(Ctx c) throws Exception {
        return switch (c.phase) {
            case "workbench" -> workbench(c);
            case "workbench-crash" -> crash(c);
            case "after-workbench-crash" -> afterCrash(c);
            default -> throw new IllegalArgumentException("알 수 없는 단계: " + c.phase);
        };
    }

    // ---------- 도구 ----------

    static String ph(Ctx c, Bot bot, String key) {
        return c.main(() -> PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(bot.id), "%" + key + "%"));
    }

    /** 확률 숫자를 보일지 바꾼다 (config.yml ui.show-chances). 시험 서버의 config.yml에는 ui 구간이 없다. */
    private static void showChances(Ctx c, boolean show) {
        var file = c.main(() -> Bukkit.getPluginManager().getPlugin("SHKTown").getDataFolder().toPath().resolve("config.yml"));
        try {
            var text = java.nio.file.Files.readString(file).replaceAll("(?m)^ui:\\R  show-chances: true\\R?", "");
            java.nio.file.Files.writeString(file, show ? text.stripTrailing() + "\nui:\n  show-chances: true\n" : text);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        c.console("shktown reload config " + Ctx.ADMIN_REASON);
        c.ticks(10);
    }

    static String wb(Ctx c, Bot bot, String key) {
        return ph(c, bot, "shkworkbench_" + key);
    }

    static int wbInt(Ctx c, Bot bot, String key) {
        return Integer.parseInt(wb(c, bot, key));
    }

    /** 인벤토리의 첫 {@code id} 묶음을 핫바 0번으로 옮겨 든다 (복사하지 않는다). */
    static boolean holdFrom(Ctx c, Bot bot, String id) {
        return c.main(() -> {
            var inv = bot.player().getInventory();
            bot.player().setGameMode(GameMode.SURVIVAL);
            inv.setHeldItemSlot(0);
            var contents = inv.getStorageContents();
            for (int slot = 0; slot < contents.length; slot++) {
                var stack = contents[slot];
                if (stack != null && !stack.isEmpty()) {
                    var key = net.momirealms.craftengine.bukkit.api.CraftEngineItems.getCustomItemId(stack);
                    if (key != null && key.toString().equals(id)) {
                        var held = inv.getItem(0);
                        inv.setItem(0, stack);
                        inv.setItem(slot, slot == 0 ? stack : held);
                        return true;
                    }
                }
            }
            return false;
        });
    }

    /** 손에 든 아이템으로 허공 우클릭. 반환: 아이템 사용 거부 여부. */
    static boolean rightClickAir(Ctx c, Bot bot) {
        return c.main(() -> {
            var p = bot.player();
            var event = new PlayerInteractEvent(p, Action.RIGHT_CLICK_AIR, p.getInventory().getItemInMainHand(), null,
                    BlockFace.SELF, EquipmentSlot.HAND);
            Bukkit.getPluginManager().callEvent(event);
            return event.useItemInHand() == Event.Result.DENY;
        });
    }

    /** 자격증 우클릭 후 문구 중 하나를 기다린다. */
    static List<String> useCertificate(Ctx c, Bot bot, String id, String... expects) {
        holdFrom(c, bot, id);
        c.run(bot::take);
        rightClickAir(c, bot);
        c.await(() -> {
            for (var e : expects) {
                if (bot.saw(e)) {
                    return true;
                }
            }
            return false;
        }, T);
        c.ticks(4);
        return c.main(bot::take);
    }

    static long owned(Ctx c, Bot bot, String license) {
        return c.coreScalar("SELECT COUNT(*) FROM player_licenses WHERE player_uuid = ? AND license_id = ?",
                bot.id.toString(), license);
    }

    static long active(Ctx c, Bot bot, String license) {
        return c.coreScalar("SELECT COUNT(*) FROM active_professional_licenses WHERE player_uuid = ? AND license_id = ?",
                bot.id.toString(), license);
    }

    static long xp(Ctx c, Bot bot, String license) {
        return c.coreScalar("SELECT experience FROM professional_license_progress WHERE player_uuid = ? AND license_id = ?",
                bot.id.toString(), license);
    }

    static String grade(Ctx c, Bot bot, String license) {
        try (var con = c.core()) {
            return Ctx.text(con, "SELECT grade_code FROM professional_license_progress WHERE player_uuid = ? AND license_id = ?",
                    bot.id.toString(), license);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static void sql(Ctx c, String statement, Object... args) {
        try (var con = c.core()) {
            Ctx.update(con, statement, args);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static void purchaseMaterials(Ctx c, Bot bot) {
        c.give(bot, LOG_E, 50);
        c.give(bot, LOG_D, 30);
        c.setBalance(bot, 400_000);
    }

    /** 작업대를 화면 없이(외부 UI 방식) 열고 열릴 때까지 기다린다. */
    static boolean openHeadless(Ctx c, Bot bot, String station) {
        c.console("shkworkbench open " + bot.name + " " + station + " none");
        return c.await(() -> !wb(c, bot, "state").equals("closed"), T);
    }

    static void startRecipe(Ctx c, Bot bot, String recipe) {
        c.command(bot, "작업대 레시피 " + recipe, null, 300);
        c.command(bot, "작업대 시작", null, 300);
    }

    static int topSize(Bot bot) {
        return bot.player().getOpenInventory().getTopInventory().getSize();
    }

    /** 열린 화면의 칸 표시 이름. 빈 칸이면 "". */
    static String label(Ctx c, Bot bot, int slot) {
        return c.main(() -> {
            var stack = bot.player().getOpenInventory().getTopInventory().getItem(slot);
            return stack == null || stack.isEmpty() ? ""
                    : PlainTextComponentSerializer.plainText().serialize(stack.effectiveName());
        });
    }

    /** 열린 화면의 칸 아이템 종류. 빈 칸이면 "". */
    static String type(Ctx c, Bot bot, int slot) {
        return c.main(() -> {
            var stack = bot.player().getOpenInventory().getTopInventory().getItem(slot);
            return stack == null || stack.isEmpty() ? "" : stack.getType().name();
        });
    }

    private static boolean shopOpen(Ctx c, Bot bot) {
        return c.main(() -> {
            var top = bot.player().getOpenInventory().getTopInventory();
            return top.getSize() >= 9 && top.getType() == InventoryType.CHEST;
        });
    }

    /** 열린 화면의 칸 설명 줄. */
    static String lore(Ctx c, Bot bot, int slot) {
        return c.main(() -> {
            var stack = bot.player().getOpenInventory().getTopInventory().getItem(slot);
            var lines = stack == null ? null : stack.lore();
            return lines == null ? "" : String.join("|",
                    lines.stream().map(PlainTextComponentSerializer.plainText()::serialize).toList());
        });
    }

    /** 열린 화면의 칸 버튼: CraftEngine ID, 바닐라면 재질 이름. */
    static String icon(Ctx c, Bot bot, int slot) {
        return c.main(() -> {
            var stack = bot.player().getOpenInventory().getTopInventory().getItem(slot);
            if (stack == null || stack.isEmpty()) {
                return "";
            }
            var id = CraftEngineItems.getCustomItemId(stack);
            return id == null ? stack.getType().name() : id.toString();
        });
    }

    /** 열린 화면의 칸에 지정된 item_model. 없으면 "". */
    static String model(Ctx c, Bot bot, int slot) {
        return c.main(() -> {
            var stack = bot.player().getOpenInventory().getTopInventory().getItem(slot);
            var model = stack == null || stack.isEmpty() ? null : stack.getItemMeta().getItemModel();
            return model == null ? "" : model.toString();
        });
    }

    /** 같은 샌드박스에서 다시 실행해도 같은 결과가 나오도록 이 단계 봇들의 전문 라이센스 기록을 지운다 (샌드박스 DB 전용). */
    static void resetBots(Ctx c, String... names) {
        try (var con = c.core()) {
            for (var name : names) {
                var id = java.util.UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8)).toString();
                for (var table : List.of("active_professional_licenses", "professional_license_progress", "professional_license_slots")) {
                    Ctx.update(con, "DELETE FROM " + table + " WHERE player_uuid = ?", id);
                }
                Ctx.update(con, "DELETE FROM player_licenses WHERE player_uuid = ? AND license_id IN "
                        + "('woodworking', 'smelting', 'recycling', 'crafting')", id);
                Ctx.update(con, "DELETE FROM player_quick_access WHERE player_uuid = ?", id);
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- workbench ----------

    static String workbench(Ctx c) throws Exception {
        var log0 = c.serverLog();
        c.scenario("WB-boot", REFS, () -> {
            boolean configOk = !log0.contains("woodworking.yml 설정 오류") && !log0.contains("smelting.yml 설정 오류")
                    && !log0.contains("workbench.yml 설정 오류");
            boolean papi = c.main(() -> PlaceholderAPI.isRegistered("shkworkbench") && PlaceholderAPI.isRegistered("shktown")
                    && PlaceholderAPI.isRegistered("shkfacility"));
            boolean commands = c.main(() -> Bukkit.getPluginCommand("목공") != null && Bukkit.getPluginCommand("제련") != null
                    && Bukkit.getPluginCommand("작업대") != null && Bukkit.getPluginCommand("전문라이센스") != null);
            c.check("WB-boot", REFS + ", LICENSE-REQ-026", configOk && papi && commands
                            && c.coreScalar("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() "
                            + "AND table_name IN ('professional_license_progress','active_professional_licenses','professional_license_slots')") == 3,
                    "설정 오류 없음=" + configOk + " placeholder 3종 등록=" + papi + " 명령=" + commands);
        });

        resetBots(c, "s16_wood", "s16_other", "s16_ui", "s16_route", "s16_wroute");
        var p = c.join("s16_wood");
        var current = new Bot[] {p};
        // 샌드박스 월드의 야간 몹이 봇을 죽이면 GUI를 열 수 없어 뒤 검사가 연쇄 실패하고,
        // 사망 상태는 플레이어 데이터에 남아 다음 실행에도 이어진다.
        c.run(() -> {
            if (p.player().isDead()) {
                p.player().setHealth(20);
            }
            p.player().setInvulnerable(true);
        });
        c.clearInventory(p);

        // 1. 구매 → 자격증 (장착 전)
        c.scenario("WB-buy", "LICENSE-REQ-015, WORKBENCH-DEC-005", () -> {
            purchaseMaterials(c, p);
            var lines = c.commandAny(p, "목공 라이센스구매", T, "구매했", "충족하지", "처리할 수 없");
            c.await(() -> c.count(p, WOOD_CERT) == 1, 5_000);
            c.check("WB-buy", "LICENSE-REQ-015", Ctx.has(lines, "구매했") && c.count(p, WOOD_CERT) == 1
                            && c.count(p, LOG_E) == 0 && c.count(p, LOG_D) == 0 && c.balance(p) == 0
                            && owned(c, p, "woodworking") == 1 && active(c, p, "woodworking") == 0
                            && "grade_3".equals(grade(c, p, "woodworking")) && xp(c, p, "woodworking") == 0,
                    lines + " 자격증=" + c.count(p, WOOD_CERT) + " 잔액=" + c.balance(p) + " 등급=" + grade(c, p, "woodworking"));
            purchaseMaterials(c, p);
            var again = c.commandAny(p, "목공 라이센스구매", T, "이미", "구매했");
            c.check("WB-buy-owned", "LICENSE-REQ-016", Ctx.has(again, "이미") && c.balance(p) == 400_000
                            && c.count(p, LOG_E) == 50 && c.count(p, WOOD_CERT) == 1,
                    "보유 중 재구매: " + again + " 잔액=" + c.balance(p));
            c.clearInventory(p);
            c.setBalance(p, 0);
        });

        // 2. 자격증 장착·중복·타인 자격증 (자격증 하나를 복제해 두 장으로 시험)
        c.scenario("WB-equip", "LICENSE-REQ-015", () -> {
            c.console("shkpro certificate " + p.name + " woodworking " + Ctx.ADMIN_REASON);
            c.await(() -> c.count(p, WOOD_CERT) == 1, T);
            var stranger = c.join("s16_other");
            c.clearInventory(stranger);
            c.run(() -> {
                var copy = findStack(p, WOOD_CERT).clone();
                copy.setAmount(1);
                stranger.player().getInventory().addItem(copy.clone());
                p.player().getInventory().addItem(copy.clone());
            });
            c.await(() -> c.count(p, WOOD_CERT) == 2, 3_000);
            var foreign = useCertificate(c, stranger, WOOD_CERT, "본인의 자격증만");
            c.check("WB-cert-foreign", "LICENSE-REQ-015", Ctx.has(foreign, "본인의 자격증만") && c.count(stranger, WOOD_CERT) == 1
                            && owned(c, stranger, "woodworking") == 0,
                    "타인 자격증: " + foreign + " 남은 자격증=" + c.count(stranger, WOOD_CERT) + " 보유 기록="
                            + owned(c, stranger, "woodworking"));
            var first = useCertificate(c, p, WOOD_CERT, "장착했", "부족", "효력");
            c.check("WB-equip", "LICENSE-REQ-015", Ctx.has(first, "장착했") && c.count(p, WOOD_CERT) == 1
                            && active(c, p, "woodworking") == 1,
                    "장착: " + first + " 남은 자격증=" + c.count(p, WOOD_CERT));
            var second = useCertificate(c, p, WOOD_CERT, "이미 장착된", "장착했");
            c.check("WB-equip-dup", "WORKBENCH-DEC-005", Ctx.has(second, "이미 장착된") && c.count(p, WOOD_CERT) == 0
                            && active(c, p, "woodworking") == 1,
                    "중복 자격증: " + second + " 남은=" + c.count(p, WOOD_CERT));
            c.run(stranger::quit);
        });

        // 3. 슬롯 부족 (재활용과 절도 1칸씩을 DB에 직접 장착해 3/3을 만든다) → 자격증 유지 → 비우고 다시 장착
        c.scenario("WB-slots", "LICENSE-REQ-013, WORKBENCH-DEC-005", () -> {
            for (var license : List.of("recycling", "theft")) {
                sql(c, "INSERT INTO player_licenses (player_uuid, license_id) VALUES (?, ?)", p.id.toString(), license);
                sql(c, "INSERT INTO active_professional_licenses (player_uuid, license_id) VALUES (?, ?)", p.id.toString(), license);
            }
            c.console("shkpro grant " + p.name + " smelting " + Ctx.ADMIN_REASON);
            c.await(() -> c.count(p, SMELT_CERT) == 1, T);
            var shortLines = useCertificate(c, p, SMELT_CERT, "칸 부족", "장착했");
            c.check("WB-slots-short", "WORKBENCH-DEC-005", Ctx.has(shortLines, "슬롯이 1칸 부족")
                            && c.count(p, SMELT_CERT) == 1 && active(c, p, "smelting") == 0,
                    "3/3에서 1칸짜리 장착: " + shortLines + " 자격증=" + c.count(p, SMELT_CERT));
            sql(c, "DELETE FROM active_professional_licenses WHERE player_uuid = ? AND license_id IN ('recycling', 'theft')", p.id.toString());
            sql(c, "DELETE FROM player_licenses WHERE player_uuid = ? AND license_id IN ('recycling', 'theft')", p.id.toString());
            var ok = useCertificate(c, p, SMELT_CERT, "장착했", "부족");
            c.check("WB-slots-after", "LICENSE-REQ-013", Ctx.has(ok, "장착했") && c.count(p, SMELT_CERT) == 0
                            && active(c, p, "smelting") == 1,
                    "슬롯 비운 뒤: " + ok);
        });

        // 4. 해제(확인 절차, 열린 작업대 닫힘) → 등급·XP 유지 → 재구매로 이어짐
        c.scenario("WB-relinquish", "LICENSE-REQ-017, WORKBENCH-DEC-005", () -> {
            sql(c, "UPDATE professional_license_progress SET grade_code = 'pre_grade_2', experience = 123 "
                    + "WHERE player_uuid = ? AND license_id = 'woodworking'", p.id.toString());
            boolean opened = openHeadless(c, p, "woodworking_basic");
            var ask = c.commandAny(p, "전문라이센스 해제 목공", T, "30초 안에", "장착하고 있지");
            boolean stillOwned = owned(c, p, "woodworking") == 1 && active(c, p, "woodworking") == 1;
            var done = c.commandAny(p, "전문라이센스 해제 목공 확인", T, "해제했", "처리할 수 없");
            boolean closed = c.await(() -> wb(c, p, "state").equals("closed"), 5_000);
            c.check("WB-relinquish", "LICENSE-REQ-017", opened && Ctx.has(ask, "30초 안에") && stillOwned
                            && Ctx.has(done, "해제했") && owned(c, p, "woodworking") == 0 && active(c, p, "woodworking") == 0
                            && "pre_grade_2".equals(grade(c, p, "woodworking")) && xp(c, p, "woodworking") == 123 && closed,
                    "확인 요청=" + ask + " 확인 전 유지=" + stillOwned + " 해제=" + done + " 작업대 닫힘=" + closed
                            + " 등급=" + grade(c, p, "woodworking") + " xp=" + xp(c, p, "woodworking"));
            // 라이센스가 없으면 열지 않고 필요 조건을 안내한다
            c.run(p::take);
            c.console("shkworkbench open " + p.name + " woodworking_basic none");
            c.await(() -> p.saw("라이센스를 장착해야"), T);
            var openLines = c.main(p::take);
            c.ticks(20);
            c.check("WB-no-license", "workbench.md GUI", Ctx.has(openLines, "라이센스를 장착해야")
                            && wb(c, p, "state").equals("closed"),
                    "안내=" + openLines + " 상태=" + wb(c, p, "state"));
            c.clearInventory(p);
            purchaseMaterials(c, p);
            var re = c.commandAny(p, "목공 라이센스구매", T, "구매했", "충족하지", "이미");
            c.await(() -> c.count(p, WOOD_CERT) == 1, 5_000);
            // 산 자격증을 아직 쓰지 않았으면 작업대가 장착하는 방법을 알린다
            c.run(p::take);
            c.console("shkworkbench open " + p.name + " woodworking_basic none");
            c.await(() -> p.saw("우클릭해 장착"), T);
            var hint = c.main(p::take);
            c.check("WB-certificate-unused", "workbench.md GUI", Ctx.has(hint, "우클릭해 장착")
                    && wb(c, p, "state").equals("closed"), "안내=" + hint);
            var eq = useCertificate(c, p, WOOD_CERT, "장착했", "부족");
            c.check("WB-reacquire", "LICENSE-REQ-017", Ctx.has(re, "구매했") && Ctx.has(eq, "장착했")
                            && "pre_grade_2".equals(grade(c, p, "woodworking")) && xp(c, p, "woodworking") == 123,
                    "재구매=" + re + " 장착=" + eq + " 등급=" + grade(c, p, "woodworking") + " xp=" + xp(c, p, "woodworking"));
            c.clearInventory(p);
        });

        // 5. 작업대 이용 자격(열기 거절)과 레시피 제작 자격(잠금)은 따로다
        c.scenario("WB-locks", REFS, () -> {
            c.command(p, "작업대 닫기", null, 300);
            c.run(p::take);
            c.console("shkworkbench open " + p.name + " woodworking_improved none");
            c.await(() -> p.saw("부터 이용할 수"), T);
            var stationLines = c.main(p::take);
            c.ticks(20);
            boolean refused = wb(c, p, "state").equals("closed");
            boolean opened = openHeadless(c, p, "woodworking_basic");
            // 유저에게는 성공률을 숨긴다. 설정을 켜면 판정에 쓰는 값이 그대로 보인다 (확률 값은 설정과 관계없다)
            String hidden = wb(c, p, "rate");
            showChances(c, true);
            String rate = wb(c, p, "rate");
            showChances(c, false);
            hidden += wb(c, p, "rate");
            var recipeLines = c.commandAny(p, "작업대 레시피 lumber_c", T, "부터 만들 수");
            boolean detail = wb(c, p, "recipe").equals("lumber_c");
            var recipeStart = c.commandAny(p, "작업대 시작", 3_000, "부터 만들 수");
            c.check("WB-locks", REFS + " §5", Ctx.has(stationLines, "부터 이용할 수") && refused && opened
                            && hidden.isEmpty() && rate.equals("72") /* D-007: E급 목재 70% + 준2급 +2%p */ && Ctx.has(recipeLines, "부터 만들 수") && detail
                            && Ctx.has(recipeStart, "부터 만들 수") && !wb(c, p, "state").equals("running"),
                    "개선 가공대(2급~)=" + stationLines + " 열기 거절=" + refused + " C목재(2급~)=" + recipeLines
                            + " 상세 선택=" + detail + " 준2급 성공률=" + rate + " 숨김=[" + hidden + "]");
        });

        // 6. 반복 생산 → 재료 부족으로 멈춤. 차감·지급·XP 정합성
        c.scenario("WB-run", "WORKBENCH-DEC-001", () -> {
            c.clearInventory(p);
            c.give(p, LOG_E, 16);
            long xp0 = xp(c, p, "woodworking");
            startRecipe(c, p, "lumber_e");
            boolean running = wb(c, p, "state").equals("running") && wb(c, p, "recipe").equals("lumber_e");
            boolean stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 30_000);
            int produced = wbInt(c, p, "produced"), failed = wbInt(c, p, "failed");
            int logs = c.count(p, LOG_E), lumber = c.count(p, LUMBER_E);
            c.await(() -> xp(c, p, "woodworking") == xp0 + 2L * produced, 5_000);
            long xp1 = xp(c, p, "woodworking");
            c.check("WB-run", "WORKBENCH-DEC-001, 3장", running && stopped && wb(c, p, "reason").equals("no_materials")
                            && lumber == produced && lost(16 - logs, 8, produced, failed) && logs < 8 && produced + failed >= 1
                            && xp1 == xp0 + 2L * produced,
                    "실행중=" + running + " 멈춤 이유=" + wb(c, p, "reason") + " 성공=" + produced + " 실패=" + failed
                            + " 남은 원목=" + logs + " 목재=" + lumber + " xp " + xp0 + "→" + xp1);
        });

        // 7. 결과 칸이 없으면 시작하지 않고 재료를 건드리지 않음
        c.scenario("WB-no-space", "WORKBENCH-DEC-001", () -> {
            c.clearInventory(p);
            c.run(() -> {
                var inv = p.player().getInventory();
                inv.setItem(0, Ctx.item(LOG_E, 16));
                for (int i = 1; i < 36; i++) {
                    inv.setItem(i, new ItemStack(Material.STONE, 64));
                }
            });
            c.command(p, "작업대 레시피 lumber_e", null, 300);
            var lines = c.commandAny(p, "작업대 시작", 5_000, "공간이 부족");
            c.ticks(40);
            c.check("WB-no-space", "WORKBENCH-DEC-001", Ctx.has(lines, "공간이 부족") && !wb(c, p, "state").equals("running")
                            && wb(c, p, "reason").equals("no_space") && c.count(p, LOG_E) == 16 && c.count(p, LUMBER_E) == 0,
                    lines + " 상태=" + wb(c, p, "state") + "/" + wb(c, p, "reason") + " 원목=" + c.count(p, LOG_E));
            c.clearInventory(p);
        });

        // 8. 외부 UI 연동 (화면 없음 + 명령 + placeholder)
        c.scenario("WB-external-ui", "workbench.md 4장", () -> {
            c.give(p, LOG_E, 64);
            startRecipe(c, p, "lumber_e");
            c.await(() -> Double.parseDouble(wb(c, p, "progress")) > 0, 5_000);
            var values = c.main(() -> {
                var map = new java.util.LinkedHashMap<String, String>();
                for (var key : List.of("state", "station", "station_name", "recipe", "recipe_name", "progress", "elapsed",
                        "duration", "remaining", "produced", "failed", "rate", "reason", "last")) {
                    map.put(key, PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(p.id), "%shkworkbench_" + key + "%"));
                }
                return map;
            });
            var status = c.commandAny(p, "작업대 상태", 3_000, "목재 가공대");
            c.command(p, "작업대 중단", null, 500);
            boolean stopped = wb(c, p, "state").equals("stopped") && wb(c, p, "reason").equals("stopped");
            // 재료·결과 placeholder: 칸 번호, 빈 칸, 멈춘 동안에도 보유 수량 갱신, 비동기 읽기
            var material = wb(c, p, "input_1_material") + " " + wb(c, p, "input_1_required") + " '"
                    + wb(c, p, "input_2_required") + "' " + wb(c, p, "output_material");
            boolean named = !wb(c, p, "input_1_name").isBlank() && !wb(c, p, "output_name").isBlank();
            int owned = wbInt(c, p, "input_1_owned");
            c.give(p, LOG_E, 5);
            boolean updated = c.await(() -> wbInt(c, p, "input_1_owned") == owned + 5, 3_000);
            var async = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    PlaceholderAPI.setPlaceholders(Bukkit.getOfflinePlayer(p.id), "%shkworkbench_input_1_required%")).join();
            c.check("WB-ui-materials", "workbench.md 4장", material.startsWith("OAK_LOG 8 '' ") && !material.endsWith("AIR") && named && updated && async.equals("8"),
                    material + " 이름=" + named + " 대기중 보유갱신=" + updated + " 비동기=" + async);
            c.check("WB-external-ui", "workbench.md 4장", values.get("state").equals("running")
                            && values.get("station").equals("woodworking_basic") && values.get("recipe").equals("lumber_e")
                            && values.get("duration").equals("1") && !values.containsValue(null)
                            && values.values().stream().noneMatch(v -> v.contains("%")) && Ctx.has(status, "목재 가공대") && stopped,
                    values + " 상태 명령=" + status + " 중단=" + stopped);
            c.command(p, "작업대 닫기", null, 300);
            c.clearInventory(p);
        });

        // 9. Core GUI: 클릭 선택·시작, 반출 차단, 닫으면 중단 (닫는 순간 상태와 인벤토리 정합)
        c.scenario("WB-gui", "WORKBENCH-DEC-001, 3장", () -> {
            c.give(p, LOG_E, 64);
            c.console("shkworkbench open " + p.name + " woodworking_basic");
            boolean opened = c.await(() -> p.player().getOpenInventory().getTopInventory().getSize() == 54, T);
            boolean selected = click(c, p, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1)
                    && c.await(() -> wb(c, p, "recipe").equals("lumber_e"), 3_000);
            // 기본 배치: 빠른 접근 0번(생산 이력은 E급 목재뿐이라 1번은 빈 칸), 전체 레시피 7번, 재료 18번(1종), 결과 25번
            String layout = c.main(() -> {
                var top = p.player().getOpenInventory().getTopInventory();
                return (top.getItem(0) != null) + " " + (top.getItem(1) == null) + " " + (top.getItem(7) != null) + " "
                        + (top.getItem(18) != null) + " " + (top.getItem(19) == null) + " " + (top.getItem(25) != null);
            });
            c.check("WB-ui-layout", "workbench.md GUI", layout.equals("true true true true true true"),
                    "0·1(빈)·7·18·19(빈)·25=" + layout);
            // 레시피 설명은 재료와 획득 아이템 두 묶음이다 (시간과 이용료는 시작 버튼에 있다)
            String tooltip = lore(c, p, 0);
            c.check("WB-ui-tooltip", "workbench-ui.md 툴팁 형식", tooltip.matches(
                    "재료\\|└ [^|]* {2,}64/\\d+\\|\\|획득 아이템\\|└ [^|]* {2,}0-1개 *"), "설명=" + tooltip);
            // 여러 칸 버튼은 가운데 칸만 그림이 보인다. 시작 버튼에는 가공 시간, 정보 칸에는 내 등급만 있다
            String side = model(c, p, 47), middle = model(c, p, 49);
            String startLore = lore(c, p, 49), infoLore = lore(c, p, 46);
            c.check("WB-ui-buttons", "workbench.md GUI", side.equals("shktown:gui/empty") && !middle.equals(side)
                            && label(c, p, 47).equals(label(c, p, 49))
                            && startLore.matches("[├└] 가공 시간 +\\| [^|]*초(\\|└ 이용료 +\\| [^|]*원)?")
                            && infoLore.matches("└ 내 등급 +\\| 목공 [^|]+"),
                    "옆 칸=" + side + " 가운데=" + middle + " 시작=" + startLore + " 정보=" + infoLore);
            String material = label(c, p, 18), output = lore(c, p, 25);
            c.check("WB-ui-texts", "workbench-ui.md 나머지 설명 문구", material.matches(".+ 64/8")
                            && lore(c, p, 18).isEmpty()
                            && output.matches("└ 획득 +\\| 0-1개 *\\|\\|이번 가공\\|├ 완성 +\\| 0개\\|└ 실패 +\\| 0회"),
                    "재료=" + material + " 결과=" + output);
            boolean blocked = click(c, p, 24, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY, -1)
                    && click(c, p, 18, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, 0)
                    && click(c, p, 72, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY, -1)
                    && click(c, p, 20, ClickType.DOUBLE_CLICK, InventoryAction.COLLECT_TO_CURSOR, -1)
                    && drag(c, p);
            boolean started = click(c, p, 47, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1)
                    && c.await(() -> wb(c, p, "state").equals("running"), 3_000);
            c.await(() -> wbInt(c, p, "produced") + wbInt(c, p, "failed") >= 2, 10_000);
            int[] atClose = c.main(() -> {
                var off = Bukkit.getOfflinePlayer(p.id);
                int produced = Integer.parseInt(PlaceholderAPI.setPlaceholders(off, "%shkworkbench_produced%"));
                int failed = Integer.parseInt(PlaceholderAPI.setPlaceholders(off, "%shkworkbench_failed%"));
                p.player().closeInventory();
                return new int[] {produced, failed, Ctx.count(p.player(), LOG_E), Ctx.count(p.player(), LUMBER_E)};
            });
            c.ticks(60);
            int logs = c.count(p, LOG_E), lumber = c.count(p, LUMBER_E);
            c.check("WB-gui", "WORKBENCH-DEC-001", opened && selected && blocked && started
                            && wb(c, p, "state").equals("closed") && logs == atClose[2] && lumber == atClose[3]
                            && lumber == atClose[0] && lost(64 - logs, 8, atClose[0], atClose[1]),
                    "열림=" + opened + " 클릭선택=" + selected + " 반출차단=" + blocked + " 클릭시작=" + started
                            + " 닫을때 성공/실패=" + atClose[0] + "/" + atClose[1] + " 원목 " + atClose[2] + "→" + logs
                            + " 목재 " + atClose[3] + "→" + lumber + " 상태=" + wb(c, p, "state"));
            c.clearInventory(p);
        });

        // 재료가 없으면 누르기 전에 시작 버튼이 이유를 보인다
        c.scenario("WB-ui-blocked", "workbench-ui.md 나머지 설명 문구", () -> {
            c.clearInventory(p);
            c.console("shkworkbench open " + p.name + " woodworking_basic");
            c.await(() -> topSize(p) == 54, T);
            click(c, p, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            c.ticks(5);
            String title = label(c, p, 49), reason = lore(c, p, 49), material = label(c, p, 18);
            c.run(() -> p.player().closeInventory());
            c.check("WB-ui-blocked", "workbench-ui.md 나머지 설명 문구", title.equals("가공할 수 없습니다")
                    && reason.equals("└ 재료가 부족합니다") && material.endsWith(" 0/8"),
                    "시작=" + title + "|" + reason + " 재료=" + material);
        });

        // 9-1. 생산 중 전체 레시피 화면 전환: 같은 인벤토리, 생산 유지, 잠긴 품목 선택 불가, 뒤로 가기·중단
        c.scenario("WB-ui-switch", "workbench.md GUI", () -> {
            c.give(p, LOG_E, 64);
            c.console("shkworkbench open " + p.name + " woodworking_basic");
            c.await(() -> topSize(p) == 54, T);
            var inventory = c.main(() -> p.player().getOpenInventory().getTopInventory());
            click(c, p, 47, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            boolean started = c.await(() -> wb(c, p, "state").equals("running"), 3_000);
            click(c, p, 7, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            c.ticks(5);
            boolean same = c.main(() -> p.player().getOpenInventory().getTopInventory().equals(inventory));
            String title = c.main(() -> p.player().getOpenInventory().getTitle());
            String first = label(c, p, 9), locked = label(c, p, 11), page = label(c, p, 52);
            c.run(p::take);
            click(c, p, 11, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            c.await(() -> p.saw("하던 작업은 계속"), T);
            var lockedLines = c.main(p::take);
            int before = wbInt(c, p, "produced") + wbInt(c, p, "failed");
            boolean continued = c.await(() -> wbInt(c, p, "produced") + wbInt(c, p, "failed") > before, 10_000);
            click(c, p, 45, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            c.ticks(5);
            boolean back = !label(c, p, 25).isEmpty() && wb(c, p, "state").equals("running")
                    && wb(c, p, "recipe").equals("lumber_e")
                    && c.main(() -> p.player().getOpenInventory().getTopInventory().equals(inventory));
            click(c, p, 47, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            boolean stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 3_000);
            c.check("WB-ui-switch", "workbench.md GUI", started && same && title.contains("전체 레시피")
                            && first.contains("E급") && locked.startsWith("[잠김]") && page.equals("1 / 1")
                            && Ctx.has(lockedLines, "하던 작업은 계속") && continued && back && stopped,
                    "시작=" + started + " 같은 인벤토리=" + same + " 제목=" + title + " 9번=" + first + " 11번=" + locked
                            + " 쪽=" + page + " 잠금=" + lockedLines + " 생산 유지=" + continued + " 뒤로=" + back
                            + " 중단=" + stopped);
            c.run(() -> p.player().closeInventory());
            c.clearInventory(p);
        });

        // 9-2. 레시피가 칸보다 많으면 페이지를 나눈다 (샌드박스 설정: 제련 목록 2칸, 레시피 4종)
        c.scenario("WB-ui-paging", "workbench.md GUI", () -> {
            c.console("shkworkbench open " + p.name + " smelting_furnace");
            c.await(() -> topSize(p) == 54, T);
            click(c, p, 7, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            String page1 = label(c, p, 52) + " " + label(c, p, 9) + "," + label(c, p, 10) + "," + label(c, p, 11);
            click(c, p, 51, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            String clamped = label(c, p, 52);
            click(c, p, 53, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            String page2 = label(c, p, 52) + " " + label(c, p, 9) + "," + label(c, p, 10);
            click(c, p, 53, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            String last = label(c, p, 52);
            click(c, p, 10, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            boolean picked = c.await(() -> wb(c, p, "recipe").equals("refined_clay"), 3_000)
                    && !label(c, p, 25).isEmpty();
            c.check("WB-ui-paging", "workbench.md GUI", page1.startsWith("1 / 2 ") && page1.endsWith(",")
                            && clamped.equals("1 / 2") && page2.startsWith("2 / 2 ") && page2.contains("정제")
                            && last.equals("2 / 2") && picked,
                    "1쪽=" + page1 + " 이전(첫 쪽)=" + clamped + " 2쪽=" + page2 + " 다음(끝 쪽)=" + last
                            + " 선택 후 생산 화면=" + picked);
            c.run(() -> p.player().closeInventory());
        });

        // 9-3. 즐겨찾기(지정 순서) → 최근 사용(실제 생산 시작) 순서, 중복 없음, 작업대별 저장
        c.scenario("WB-quick", "workbench.md GUI", () -> {
            openHeadless(c, p, "woodworking_basic");
            c.command(p, "작업대 즐겨찾기 lumber_c", null, 300);
            c.command(p, "작업대 즐겨찾기 lumber_d 1", null, 300);
            c.command(p, "작업대 닫기", null, 300);
            String rows = "SELECT COUNT(*) FROM player_quick_access WHERE player_uuid = ? AND scope = ? AND kind = ?";
            boolean saved = c.await(() -> c.coreScalar(rows, p.id.toString(), "workbench:woodworking_basic", "F") == 2, T);
            long recent = c.coreScalar(rows, p.id.toString(), "workbench:woodworking_basic", "R");
            long other = c.coreScalar(rows, p.id.toString(), "workbench:woodworking_improved", "F");
            // 같은 유형이면 연 위치가 달라도 같은 목록을 쓴다
            var home = c.main(() -> p.player().getLocation());
            c.run(() -> p.player().teleport(home.clone().add(30, 0, 30)));
            c.console("shkworkbench open " + p.name + " woodworking_basic");
            c.await(() -> topSize(p) == 54, T);
            String slots = label(c, p, 0) + "," + label(c, p, 1) + "," + label(c, p, 2) + "," + label(c, p, 3);
            String selected = wb(c, p, "recipe");
            c.check("WB-quick", "workbench.md GUI", saved && recent == 1 && other == 0 && selected.equals("lumber_d")
                            && slots.matches("[^,]*D급[^,]*,(★ )?\\[잠김][^,]*C급[^,]*,[^,]*E급[^,]*,"),
                    "저장=" + saved + " 최근=" + recent + " 다른 작업대=" + other + " 칸=" + slots + " 기본 선택=" + selected);
            // 잠긴 품목: 결과물 아이콘 종류는 그대로 두고 잠금 조건을 보인다
            String listType = type(c, p, 1);
            click(c, p, 1, ClickType.LEFT, InventoryAction.PICKUP_ALL, -1);
            boolean detail = c.await(() -> wb(c, p, "recipe").equals("lumber_c"), 3_000);
            String outputType = type(c, p, 25);
            String lore = lore(c, p, 25);
            c.check("WB-locked-icon", "workbench.md GUI", detail && listType.equals(outputType)
                            && !listType.isEmpty() && lore.contains("필요 등급"),
                    "목록 아이콘=" + listType + " 결과 아이콘=" + outputType + " 설명=" + lore);
            c.run(() -> p.player().closeInventory());
            c.run(() -> p.player().teleport(home));
        });

        // 9-4. 전체 레시피 필터(전체·즐겨찾기·제작 가능), 우클릭·Shift 클릭 즐겨찾기, 비활성 시작 버튼, 선택과 즐겨찾기 독립
        c.scenario("WB-filters", "workbench.md GUI", () -> {
            var left = ClickType.LEFT;
            var pick = InventoryAction.PICKUP_ALL;
            c.clearInventory(p);
            c.console("shkworkbench open " + p.name + " woodworking_basic");
            c.await(() -> topSize(p) == 54, T);
            click(c, p, 7, left, pick, -1);
            click(c, p, 3, left, pick, -1);
            String fav = label(c, p, 9) + "|" + label(c, p, 10) + "|" + label(c, p, 11);
            click(c, p, 6, left, pick, -1);
            String none = label(c, p, 9) + "/" + type(c, p, 9);
            c.give(p, LOG_E, 64);
            click(c, p, 6, left, pick, -1);
            String craft = label(c, p, 9);
            boolean onlyOpen = true;
            for (int slot = 9; slot < 13; slot++) {
                onlyOpen &= !label(c, p, slot).contains("잠김");
            }
            // 화면을 오가도 필터를 유지한다
            click(c, p, 45, left, pick, -1);
            click(c, p, 7, left, pick, -1);
            boolean kept = label(c, p, 9).equals(craft) && !craft.isEmpty();
            // 전체에서 우클릭으로 등록 → 즐겨찾기 필터 순서는 D, C, E
            click(c, p, 0, left, pick, -1);
            click(c, p, 9, ClickType.RIGHT, InventoryAction.PICKUP_HALF, -1);
            c.ticks(5);
            click(c, p, 3, left, pick, -1);
            String added = label(c, p, 9) + "|" + label(c, p, 10) + "|" + label(c, p, 11);
            // 즐겨찾기 필터에서 Shift+우클릭: D가 한 칸 뒤로 → C, D, E
            click(c, p, 9, ClickType.SHIFT_RIGHT, InventoryAction.MOVE_TO_OTHER_INVENTORY, -1);
            c.ticks(5);
            String moved = label(c, p, 9) + "|" + label(c, p, 10) + "|" + label(c, p, 11);
            // 잠긴 C를 상세로: 시작 버튼은 비활성 아이콘이고 눌러도 시작하지 않는다
            click(c, p, 9, left, pick, -1);
            boolean lockedSel = c.await(() -> wb(c, p, "recipe").equals("lumber_c"), 3_000);
            String disabled = icon(c, p, 47) + "/" + icon(c, p, 45);
            click(c, p, 47, left, pick, -1);
            c.ticks(10);
            boolean notStarted = !wb(c, p, "state").equals("running");
            // 열 수 있는 E: 시작 버튼 활성, 별 해제 → 다시 C를 고르면 C의 즐겨찾기 상태를 보인다
            click(c, p, 7, left, pick, -1);
            click(c, p, 0, left, pick, -1);
            click(c, p, 9, left, pick, -1);
            boolean openSel = c.await(() -> wb(c, p, "recipe").equals("lumber_e"), 3_000);
            String enabled = icon(c, p, 47) + "/" + icon(c, p, 45);
            click(c, p, 45, left, pick, -1);
            c.ticks(5);
            String eOff = icon(c, p, 45);
            click(c, p, 7, left, pick, -1);
            click(c, p, 11, left, pick, -1);
            c.ticks(5);
            String cOn = icon(c, p, 45);
            // 정리: 남은 즐겨찾기를 우클릭으로 모두 해제
            click(c, p, 7, left, pick, -1);
            click(c, p, 3, left, pick, -1);
            click(c, p, 9, ClickType.RIGHT, InventoryAction.PICKUP_HALF, -1);
            c.ticks(3);
            click(c, p, 9, ClickType.RIGHT, InventoryAction.PICKUP_HALF, -1);
            c.ticks(3);
            String empty = label(c, p, 9);
            c.check("WB-filters", "workbench.md GUI", fav.matches("[^|]*D급[^|]*\\|[^|]*C급[^|]*\\|")
                            && none.contains("없습니다") && none.endsWith("BARRIER") && craft.contains("E급") && onlyOpen && kept
                            && added.matches("[^|]*D급[^|]*\\|[^|]*C급[^|]*\\|[^|]*E급[^|]*")
                            && moved.matches("[^|]*C급[^|]*\\|[^|]*D급[^|]*\\|[^|]*E급[^|]*")
                            && lockedSel && disabled.equals("shktown:icons/wb_start_disabled/shktown:icons/wb_favorite_on") && notStarted
                            && openSel && enabled.equals("shktown:icons/wb_start/shktown:icons/wb_favorite_on") && eOff.equals("shktown:icons/wb_favorite_off")
                            && cOn.equals("shktown:icons/wb_favorite_on") && empty.contains("없습니다"),
                    "즐겨찾기=" + fav + " 제작가능(재료없음)=" + none + " 제작가능=" + craft + " 잠김없음=" + onlyOpen
                            + " 필터유지=" + kept + " 우클릭등록=" + added + " 순서이동=" + moved + " 잠긴시작/별="
                            + disabled + " 미시작=" + notStarted + " 열린시작/별=" + enabled + " E별해제=" + eOff
                            + " C별=" + cOn + " 정리후=" + empty);
            c.run(() -> p.player().closeInventory());
            c.clearInventory(p);
        });

        // 10. 거리 이탈
        c.scenario("WB-distance", "WORKBENCH-DEC-001", () -> {
            c.give(p, LOG_E, 64);
            openHeadless(c, p, "woodworking_basic");
            startRecipe(c, p, "lumber_e");
            var home = c.main(() -> p.player().getLocation());
            c.run(p::take);
            c.run(() -> p.player().teleport(home.clone().add(20, 0, 0)));
            boolean closed = c.await(() -> wb(c, p, "state").equals("closed"), 5_000);
            var lines = c.main(p::take);
            c.run(() -> p.player().teleport(home));
            c.check("WB-distance", "WORKBENCH-DEC-001", closed && Ctx.has(lines, "멀어져"), "닫힘=" + closed + " " + lines);
            c.clearInventory(p);
        });

        // 11. 등록된 블록 우클릭으로 열기
        c.scenario("WB-block", REFS, () -> {
            var block = c.main(() -> {
                var b = Bukkit.getWorlds().getFirst().getBlockAt(BX, BY, BZ);
                b.setType(Material.CRAFTING_TABLE);
                p.player().teleport(b.getLocation().add(1.5, 0, 0.5));
                p.player().getInventory().setItem(0, null);
                return b;
            });
            boolean denied = c.main(() -> {
                var event = new PlayerInteractEvent(p.player(), Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.UP,
                        EquipmentSlot.HAND);
                Bukkit.getPluginManager().callEvent(event);
                return event.useInteractedBlock() == Event.Result.DENY;
            });
            boolean opened = c.await(() -> p.player().getOpenInventory().getTopInventory().getSize() == 54
                    && wb(c, p, "station").equals("woodworking_basic"), T);
            c.check("WB-block", REFS, opened && denied, "블록 열기=" + opened + " 바닐라 작업대 차단=" + denied);
            c.run(() -> p.player().closeInventory());
        });

        // 12. 제련: 재료 2종 + 실패 시 재료 개당 20% 파괴(D-007), 등급 제한, 등급 무관 레시피
        c.scenario("WB-smelt", "WORKBENCH-DEC-001, §5", () -> {
            c.clearInventory(p);
            c.give(p, COAL, 6);
            c.give(p, COPPER_ORE, 3);
            openHeadless(c, p, "smelting_furnace");
            var steel = c.commandAny(p, "작업대 레시피 steel_ingot", 3_000, "부터 만들 수");
            startRecipe(c, p, "copper_ingot");
            boolean stopped = c.await(() -> wb(c, p, "state").equals("stopped"), 30_000);
            int produced = wbInt(c, p, "produced"), failed = wbInt(c, p, "failed");
            int coal = c.count(p, COAL), ore = c.count(p, COPPER_ORE), ingot = c.count(p, COPPER);
            c.command(p, "작업대 레시피 refined_clay", null, 500);
            boolean clay = wb(c, p, "recipe").equals("refined_clay");
            c.check("WB-smelt", "§5", stopped && ingot == produced && lost((6 - coal) + (3 - ore), 3, produced, failed)
                            && (6 - coal) >= 2 * produced && (3 - ore) >= produced && Ctx.has(steel, "부터 만들 수") && clay,
                    "성공/실패=" + produced + "/" + failed + " 석탄=" + coal + " 광석=" + ore + " 주괴=" + ingot
                            + " 강철 잠금=" + steel + " 정제점토 선택=" + clay + " 이유=" + wb(c, p, "reason"));
            c.command(p, "작업대 닫기", null, 300);
            c.clearInventory(p);
        });

        // 13. S14.5·S15 placeholder 유지
        c.scenario("WB-regression-placeholders", "S14.5 npc-gui, S15", () -> {
            var u = c.join("s16_ui");
            c.console("shktown-tutorial-complete " + u.id);
            boolean living = c.await(() -> {
                var v = ph(c, u, "shktown_status_woodcutting_grade");
                return !v.equals("...") && !v.equals("-") && !v.contains("%");
            }, T);
            boolean credit = c.await(() -> ph(c, u, "shkfacility_credit").matches("\\d+"), T);
            c.check("WB-regression-placeholders", "S14.5, S15", living && credit,
                    "벌목 등급=" + ph(c, u, "shktown_status_woodcutting_grade") + " 소유="
                            + ph(c, u, "shktown_status_woodcutting_owned") + " 크레딧=" + ph(c, u, "shkfacility_credit"));
        });

        // 14. UltimateShop 5.4.0 + SHKShopStock: 목재 상점 판매, 재고 상한(샌드박스 3) 보정
        c.scenario("WB-shop-stock", "UltimateShop 5.4.0, shop-stock", () -> {
            // 앞 단계(main의 장애 시나리오)가 상점 차단기를 BLOCKED로 남겼으면 운영 절차(/shkmarket reset)로 풀고 확인한다.
            // 그대로 두면 차단기가 의도대로 모든 판매를 API_CANCEL해 상점 결함처럼 보인다 (033511).
            String breaker = Phases.breakerState(c);
            if (!"ALLOWED".equals(breaker)) {
                var admin = c.join(Phases.ADMIN_NAME, Phases.ADMIN_PERMS);
                c.await(() -> "BLOCKED".equals(Phases.breakerState(c)) || "ALLOWED".equals(Phases.breakerState(c)), 90_000);
                long version = c.coreScalar("SELECT version FROM market_breaker");
                c.command(admin, "shkmarket reset " + version + " S16 목재 상점 확인", "v", T);
                c.await(() -> "ALLOWED".equals(Phases.breakerState(c)), T);
                c.plugin.getLogger().info("[RT] WB-shop-stock 시작 전 상점 차단기 " + breaker + " → " + Phases.breakerState(c));
            }
            var log = c.serverLog();
            boolean stockOn = log.contains("UltimateShop 재고 상한 처리를 활성화했") && !log.contains("지원하지 않는 UltimateShop");
            c.clearInventory(p);
            c.give(p, LUMBER_E, 5);
            c.setBalance(p, 0);
            var statuses = c.main(() -> {
                var shop = ConfigManager.configManager.getShop("shk_woodworking");
                if (shop == null) {
                    return List.of("상점 없음");
                }
                var item = shop.getProduct("A");
                var out = new java.util.ArrayList<String>();
                for (int i = 0; i < 5; i++) {
                    out.add(SellProductMethod.startSell(item, p.player(), true, false, 1).getStatus().name());
                }
                out.add("sell-times=" + CacheManager.cacheManager.serverCache.getUseTimesCache(item).getSellUseTimes());
                return out;
            });
            c.check("WB-shop-stock", "UltimateShop 5.4.0", stockOn && statuses.stream().filter("DONE"::equals).count() == 5
                            && statuses.contains("sell-times=3") && c.count(p, LUMBER_E) == 0 && c.balance(p) > 0,
                    "재고 플러그인=" + stockOn + " " + statuses + " 잔액=" + c.balance(p));
            c.clearInventory(p);
        });

        // 14.5 일반 유저가 직접 치는 /shop menu는 막히고(POL-061), NPC처럼 콘솔이 열어 주면 열린다.
        c.scenario("WB-npc-player-shop-menu", "POL-061", () -> {
            var plain = c.join("s16_plain");
            c.run(() -> plain.player().setOp(false));
            var said = c.command(plain, "shop menu shk_woodworking", null, 1_500);
            boolean typed = shopOpen(c, plain);
            c.console("shop menu shk_woodworking " + plain.name);
            boolean opened = c.await(() -> shopOpen(c, plain), T);
            c.check("WB-npc-player-shop-menu", "POL-061", !typed && opened,
                    "직접 친 명령으로 열림=" + typed + " 받은 문구=" + said + " 콘솔이 열어 줌=" + opened);
        });

        // 14.6 관리 명령은 권한이 없는 일반 플레이어에게 거부되어야 한다(시연 계정은 비OP). 효과(잔액·보유)도 함께 확인한다.
        // 농지관리·도축장관리는 생활 직업 모듈이 켜진 단계에서만 등록되므로 여기서 제외한다(코드 점검만 완료).
        c.scenario("WB-admin-denied", "관리 명령 비OP 거부", () -> {
            var plain = c.join("s16_denied");
            c.run(() -> plain.player().setOp(false));
            c.setBalance(plain, 1_000);
            var lines = List.of(
                    "shkgift give s16_denied shktown:woodworking_license 1",
                    "shklicense give s16_denied mining",
                    "shkcredit give s16_denied 500",
                    "shkstorage open s16_denied plaza",
                    "shkstore sell s16_denied",
                    "shkjob start s16_denied store",
                    "shktreasury status",
                    "shkmarket status",
                    "shktx pending");
            var leaked = new java.util.ArrayList<String>();
            var basis = new java.util.ArrayList<String>();
            for (var line : lines) {
                var said = c.command(plain, line, null, 250);
                var root = Bukkit.getPluginCommand(line.split(" ")[0]);
                String declared = root == null ? null : root.getPermission();
                // 명령별 판정 근거: plugin.yml에 permission이 선언된 명령은 Bukkit 권한 검사(거부 문구가 번역 컴포넌트라
                // 받지 못한다, 1de545b 이후), 선언이 없는 명령은 핸들러의 거부 문구. 효과(잔액·자격증)는 아래에서 함께 본다.
                boolean denied;
                if (declared != null) {
                    denied = !c.main(() -> root.testPermissionSilent(plain.player()));
                    basis.add(root.getName() + "=권한(" + declared + ")");
                } else {
                    denied = Ctx.has(said, "권한") || Ctx.has(said, "permission");
                    basis.add(line.split(" ")[0] + "=문구");
                }
                if (!denied) {
                    leaked.add(line + " => " + said);
                }
            }
            // plugin.yml에 permission이 있는 명령은 Bukkit이 막는다. 거부 문구는 번역 컴포넌트라 받지 못하므로 권한 판정을 직접 본다.
            for (var name : List.of("shkpro", "shkworkbench", "shkui", "shkshopqty", "shkshoptrade", "shkdev")) {
                boolean allowed = c.main(() -> Bukkit.getPluginCommand(name).testPermissionSilent(plain.player()));
                if (allowed) {
                    leaked.add(name + " => 권한 판정 허용");
                }
            }
            boolean untouched = c.balance(plain) == 1_000 && c.count(plain, WOOD_CERT) == 0;
            c.check("WB-admin-denied", "관리 명령 비OP 거부", leaked.isEmpty() && untouched,
                    "거부되지 않은 명령=" + leaked + " 잔액 유지·자격증 없음=" + untouched + " 판정 근거=" + basis);
        });

        // 14b. 연결 흐름(시연 경로 6): 일반 플레이어 한 계정이 라이센스 구매 → 장착 → 작업대 가공 → 상점 판매 → 잔액 증가.
        // 채집은 별도 단계(재료는 채집 결과를 대신 지급)이고, 이 계정은 OP도 관리 명령도 쓰지 않는다.
        c.scenario("ROUTE-smelting-flow", "시연 경로 6, LICENSE-REQ-015, WORKBENCH-DEC-005", () -> {
            var r = c.join("s16_route");
            c.run(() -> r.player().setInvulnerable(true));
            c.clearInventory(r);
            c.give(r, COAL, 60);
            c.give(r, COPPER_ORE, 40);
            c.setBalance(r, 400_000);
            var buy = c.commandAny(r, "제련 라이센스구매", T, "구매했", "충족하지", "처리할 수 없");
            c.await(() -> c.count(r, SMELT_CERT) == 1, 5_000);
            boolean bought = Ctx.has(buy, "구매했") && c.count(r, SMELT_CERT) == 1 && c.balance(r) == 0;
            var equip = useCertificate(c, r, SMELT_CERT, "장착했", "부족");
            boolean equipped = Ctx.has(equip, "장착했") && active(c, r, "smelting") == 1;
            boolean opened = openHeadless(c, r, "smelting_furnace");
            startRecipe(c, r, "copper_ingot");
            boolean made = c.await(() -> wbInt(c, r, "produced") >= 2, 30_000);
            c.command(r, "작업대 중단", null, 500);
            c.command(r, "작업대 닫기", null, 300);
            int ingots = c.count(r, COPPER);
            double before = c.balance(r);
            var sold = c.main(() -> {
                var shop = ConfigManager.configManager.getShop("shk_smelting");
                if (shop == null) {
                    return List.of("상점 없음");
                }
                var item = shop.getProduct("A");
                var out = new java.util.ArrayList<String>();
                for (int i = 0; i < Math.min(ingots, 2); i++) {
                    out.add(SellProductMethod.startSell(item, r.player(), true, false, 1).getStatus().name());
                }
                return out;
            });
            boolean sellOk = !sold.isEmpty() && sold.stream().allMatch("DONE"::equals);
            double after = c.balance(r);
            c.check("ROUTE-smelting-flow", "시연 경로 6", bought && equipped && opened && made && ingots >= 2 && sellOk
                            && after > before && c.count(r, COPPER) == ingots - sold.size(),
                    "구매=" + bought + " 장착=" + equipped + " 작업대 열림=" + opened + " 주괴 2개 이상 산출=" + made + "(" + ingots + ")"
                            + " 판매=" + sold + " 잔액 " + before + "→" + after + " 안내=" + buy + " / " + equip);
            c.clearInventory(r);
            c.run(r::quit);
        });

        // 14c. 연결 흐름(시연 경로 5, 목공): 일반 플레이어 한 계정이 라이센스 구매 → 장착 → 작업대 가공 → 상점 판매 → 잔액 증가.
        // 상품 A의 재고 상한은 WB-shop-stock이 이미 채웠을 수 있어, 판매 성공과 잔액 증가만 확인한다(상한 동작은 그 시나리오 소관).
        c.scenario("ROUTE-woodworking-flow", "시연 경로 5, LICENSE-REQ-015, WORKBENCH-DEC-005", () -> {
            var r = c.join("s16_wroute");
            c.run(() -> r.player().setInvulnerable(true));
            c.clearInventory(r);
            purchaseMaterials(c, r);
            var buy = c.commandAny(r, "목공 라이센스구매", T, "구매했", "충족하지", "처리할 수 없");
            c.await(() -> c.count(r, WOOD_CERT) == 1, 5_000);
            boolean bought = Ctx.has(buy, "구매했") && c.count(r, WOOD_CERT) == 1 && c.balance(r) == 0;
            var equip = useCertificate(c, r, WOOD_CERT, "장착했", "부족");
            boolean equipped = Ctx.has(equip, "장착했") && active(c, r, "woodworking") == 1;
            c.give(r, LOG_E, 40);
            boolean opened = openHeadless(c, r, "woodworking_basic");
            startRecipe(c, r, "lumber_e");
            boolean made = c.await(() -> wbInt(c, r, "produced") >= 1, 45_000);
            c.command(r, "작업대 중단", null, 500);
            c.command(r, "작업대 닫기", null, 300);
            int lumber = c.count(r, LUMBER_E);
            double before = c.balance(r);
            var sold = c.main(() -> {
                var shop = ConfigManager.configManager.getShop("shk_woodworking");
                if (shop == null) {
                    return List.of("상점 없음");
                }
                return List.of(SellProductMethod.startSell(shop.getProduct("A"), r.player(), true, false, 1).getStatus().name());
            });
            double after = c.balance(r);
            c.check("ROUTE-woodworking-flow", "시연 경로 5", bought && equipped && opened && made && lumber >= 1
                            && sold.equals(List.of("DONE")) && after > before && c.count(r, LUMBER_E) == lumber - 1,
                    "구매=" + bought + " 장착=" + equipped + " 작업대 열림=" + opened + " 목재 산출=" + made + "(" + lumber + ")"
                            + " 판매=" + sold + " 잔액 " + before + "→" + after + " 안내=" + buy + " / " + equip);
            c.clearInventory(r);
            c.run(r::quit);
        });

        // 15. 퇴장하면 멈추고, 재접속 인벤토리는 경험치(성공 수)와 맞는다
        c.scenario("WB-quit", "WORKBENCH-DEC-001", () -> {
            c.give(p, LOG_E, 64);
            long xp0 = xp(c, p, "woodworking");
            openHeadless(c, p, "woodworking_basic");
            startRecipe(c, p, "lumber_e");
            c.await(() -> wbInt(c, p, "produced") + wbInt(c, p, "failed") >= 2, 10_000);
            c.run(p::quit);
            c.sleep(3_000);
            long xp1 = xp(c, p, "woodworking");
            c.sleep(2_000);
            long xp2 = xp(c, p, "woodworking");
            String state = wb(c, p, "state");
            var back = c.join("s16_wood");
            int logs = c.count(back, LOG_E), lumber = c.count(back, LUMBER_E);
            long successes = (xp1 - xp0) / 2;
            c.check("WB-quit", "WORKBENCH-DEC-001", state.equals("closed") && xp1 == xp2 && lumber == successes
                            && 64 - logs >= 8 * lumber,
                    "퇴장 후 상태=" + state + " xp " + xp0 + "→" + xp1 + "→" + xp2 + " 재접속 원목=" + logs + " 목재=" + lumber);
            c.clearInventory(back);
            current[0] = back;
        });

        RecyclingPhases.run(c);
        BenchPlacePhases.run(c);
        NavPhases.run(c);
        NoticePhases.run(c);
        // 주기 저장 통계 (R0-②, QA G-4): 이 단계의 모든 생산 주기에서 saveData에 걸린 시간. 결과 JSON에 남겨 측정한다.
        c.scenario("WB-save-timing", "R0-② 주기 저장, QA G-4", () -> {
            String stats = c.main(() -> PlaceholderAPI.setPlaceholders((org.bukkit.OfflinePlayer) null, "%shkworkbench_save_stats%"));
            String[] v = stats.split(",");
            boolean recorded = v.length == 4 && Long.parseLong(v[0]) > 0;
            c.check("WB-save-timing", "R0-② 주기 저장, QA G-4", recorded,
                    "횟수=" + (v.length > 0 ? v[0] : "?") + " 평균us=" + (v.length > 1 ? v[1] : "?") + " 최대us="
                            + (v.length > 2 ? v[2] : "?") + " 10ms초과=" + (v.length > 3 ? v[3] : "?") + " (원문 " + stats + ")");
        });
        // 점검(드레인) 중단은 같은 서버에서 관찰할 수 없어(곧 꺼짐) 여기서 확인하지 않는다. 종료 시 세션 정리는 WorkbenchEngine.disable.
        return "stop";
    }

    static ItemStack findStack(Bot bot, String id) {
        for (var stack : bot.player().getInventory().getStorageContents()) {
            if (stack != null && !stack.isEmpty()) {
                var key = net.momirealms.craftengine.bukkit.api.CraftEngineItems.getCustomItemId(stack);
                if (key != null && key.toString().equals(id)) {
                    return stack;
                }
            }
        }
        throw new IllegalStateException("인벤토리에 없음: " + id);
    }

    /** 열린 화면에서 클릭 이벤트를 발생시킨다. 반환: 취소 여부. */
    static boolean click(Ctx c, Bot bot, int raw, ClickType type, InventoryAction action, int key) {
        return c.main(() -> {
            var view = bot.player().getOpenInventory();
            view.setCursor(null);
            var slotType = raw < view.getTopInventory().getSize() ? InventoryType.SlotType.CONTAINER
                    : InventoryType.SlotType.QUICKBAR;
            var event = key >= 0 ? new InventoryClickEvent(view, slotType, raw, type, action, key)
                    : new InventoryClickEvent(view, slotType, raw, type, action);
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    static boolean drag(Ctx c, Bot bot) {
        return c.main(() -> {
            var view = bot.player().getOpenInventory();
            var event = new InventoryDragEvent(view, null, Ctx.item(LOG_E, 2), false,
                    Map.of(20, Ctx.item(LOG_E, 1), 21, Ctx.item(LOG_E, 1)));
            Bukkit.getPluginManager().callEvent(event);
            return event.isCancelled();
        });
    }

    // ---------- 강제 종료 ----------

    /** 장착·원목 64개 지급 → 저장 → 생산 3주기 이상 → 저장 없이 강제 종료. */
    static String crash(Ctx c) throws Exception {
        resetBots(c, "s16_crash");
        var p = c.join("s16_crash");
        c.clearInventory(p);
        c.console("shkpro grant " + p.name + " woodworking " + Ctx.ADMIN_REASON);
        c.await(() -> owned(c, p, "woodworking") == 1, T);
        c.console("shkpro equip " + p.name + " woodworking " + Ctx.ADMIN_REASON);
        c.await(() -> active(c, p, "woodworking") == 1, T);
        c.clearInventory(p);
        c.give(p, LOG_E, 64);
        c.run(() -> p.player().saveData());
        long xp0 = xp(c, p, "woodworking");
        openHeadless(c, p, "woodworking_basic");
        startRecipe(c, p, "lumber_e");
        c.await(() -> wbInt(c, p, "produced") + wbInt(c, p, "failed") >= 3, 15_000);
        int[] snap = c.main(() -> {
            var off = Bukkit.getOfflinePlayer(p.id);
            return new int[] {Integer.parseInt(PlaceholderAPI.setPlaceholders(off, "%shkworkbench_produced%")),
                    Integer.parseInt(PlaceholderAPI.setPlaceholders(off, "%shkworkbench_failed%")),
                    Ctx.count(p.player(), LOG_E), Ctx.count(p.player(), LUMBER_E)};
        });
        // 비동기 경험치 기록이 끝날 시간을 준다 (실제 장애와 같은 조건: 기록은 끝났고 인벤토리는 저장 전).
        c.sleep(1_500);
        var props = new Properties();
        props.setProperty("xp0", Long.toString(xp0));
        props.setProperty("produced", Integer.toString(snap[0]));
        props.setProperty("failed", Integer.toString(snap[1]));
        props.setProperty("logs", Integer.toString(snap[2]));
        props.setProperty("lumber", Integer.toString(snap[3]));
        try (var out = Files.newBufferedWriter(c.plugin.getDataFolder().toPath().resolve(CRASH_FILE), StandardCharsets.UTF_8)) {
            props.store(out, "workbench-crash");
        }
        c.check("WB-CRASH-before", REFS + " 3장", snap[0] + snap[1] >= 3 && snap[3] == snap[0],
                "종료 직전 성공/실패=" + snap[0] + "/" + snap[1] + " 원목=" + snap[2] + " 목재=" + snap[3] + " xp0=" + xp0);
        return "halt";
    }

    static String afterCrash(Ctx c) throws Exception {
        var props = new Properties();
        try (var in = Files.newBufferedReader(c.plugin.getDataFolder().toPath().resolve(CRASH_FILE), StandardCharsets.UTF_8)) {
            props.load(in);
        }
        long xp0 = Long.parseLong(props.getProperty("xp0"));
        int produced = Integer.parseInt(props.getProperty("produced"));
        var p = c.join("s16_crash");
        int logs = c.count(p, LOG_E), lumber = c.count(p, LUMBER_E);
        long xp = xp(c, p, "woodworking");
        boolean noDupe = logs + 8 * lumber <= 64 && lumber >= 0;
        boolean rolledBack = logs == 64 && lumber == 0;
        c.check("WB-CRASH-items", REFS + " 3장", noDupe && rolledBack,
                "재시작 후 원목=" + logs + " 목재=" + lumber + " (저장 시점 원목 64·목재 0으로 되돌아감=" + rolledBack + ", 복제 없음=" + noDupe + ")");
        c.check("WB-CRASH-xp", REFS + " 3장 위험", xp >= xp0 + 2L * produced,
                "DB 경험치 " + xp0 + "→" + xp + " (아이템은 되돌아가고 경험치는 남음: 차이 " + (xp - xp0) + ")");
        c.check("WB-CRASH-session", REFS, wb(c, p, "state").equals("closed"), "재시작 후 작업대 상태=" + wb(c, p, "state"));
        // workbench 단계에서 s16_wood가 저장한 즐겨찾기가 재시작 후에도 읽히는지
        var quick = c.join("s16_wood");
        c.run(() -> quick.player().setInvulnerable(true));
        boolean opened = openHeadless(c, quick, "woodworking_basic");
        c.check("WB-quick-restart", "workbench.md GUI", opened && wb(c, quick, "recipe").equals("lumber_d"),
                "열림=" + opened + " 기본 선택=" + wb(c, quick, "recipe"));
        c.command(quick, "작업대 닫기", null, 300);
        return "stop";
    }

    /**
     * 목공·제련 개정(D-007): 성공은 재료를 모두 쓰고, 실패는 재료 개당 20% 독립 파괴라 0~전부를 잃는다.
     * 잃은 재료 수가 성공분 이상, 성공분 + 실패마다 재료 전부 이하인지 본다.
     */
    static boolean lost(int lost, int perCycle, int produced, int failed) {
        return lost >= perCycle * produced && lost <= perCycle * (produced + failed);
    }
}
