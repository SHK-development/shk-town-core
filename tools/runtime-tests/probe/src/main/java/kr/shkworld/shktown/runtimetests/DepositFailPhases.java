package kr.shkworld.shktown.runtimetests;

import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import static kr.shkworld.shktown.runtimetests.Phases.MINING;
import static kr.shkworld.shktown.runtimetests.Phases.T;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LOG_E;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.plugin.ServicePriority;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

/**
 * D-005 F 입금 실패 주입 (T-CORE-021, QA M-2). 단계 {@code deposit-fail}. 아이템→돈 3경로(편의점 매입 StoreBuyback,
 * 전당포 판매 Pawnshop/PawnDesk, 직업 교환 LivingJobCommands.trade)는 "입금 → 회수" 순서라 입금이 실패하면 아무것도
 * 회수하지 않아야 한다. 세 경로 모두 호출할 때마다 Vault 제공자를 찾으므로, 프로브가 MeowEco를 감싼 제공자를
 * 가장 높은 우선순위로 등록해 실패를 주입한다.
 * <ul>
 *   <li>DF-*-deposit: 입금 실패 → 아이템 그대로, 잔액 그대로, WARNING 로그(편의점·전당포) 또는 실패 안내(교환).</li>
 *   <li>DF-*-refund: 입금은 성공하지만 그 사이 아이템이 사라지고(같은 틱 변경 모사) 되돌리기 출금도 실패 →
 *       SEVERE "수동 확인 필요" 로그. 운영자가 대조할 수 있게 남는지가 확인 대상이다.</li>
 * </ul>
 * 실행기가 pawnshop.enabled를 켠다. 기본 설정(main과 같은 채광 교환)을 쓴다.
 */
final class DepositFailPhases {
    private static final String REFS = "D-005 F, T-QA-007 M-2";
    private static final String BATTERY = "shktown:recycling_battery";
    private static final long BATTERY_PRICE = 20_000;
    private static final String MAGNIFIER = "shktown:crafting_magnifier";
    private static final String BAG = "shktown:theft_vinyl_bag";

    private DepositFailPhases() {}

    /** 주입 방식. */
    private enum Fault { FAIL_DEPOSIT, VANISH_THEN_FAIL_REFUND }

    /** MeowEco를 감싸 지정한 플레이어의 입금·출금에 실패를 주입한다. */
    private static final class Injector {
        final Map<UUID, Fault> faults = new ConcurrentHashMap<>();
        final Map<UUID, Runnable> vanish = new ConcurrentHashMap<>();
        Economy proxy;

        void install(Ctx c) {
            c.run(() -> {
                var real = Bukkit.getServicesManager().getRegistration(Economy.class).getProvider();
                proxy = (Economy) Proxy.newProxyInstance(Economy.class.getClassLoader(), new Class<?>[] {Economy.class},
                        (self, method, args) -> {
                            var target = args != null && args.length == 2 && args[0] instanceof OfflinePlayer p
                                    && args[1] instanceof Double ? p.getUniqueId() : null;
                            var fault = target == null ? null : faults.get(target);
                            if (fault != null && method.getName().equals("depositPlayer")) {
                                if (fault == Fault.FAIL_DEPOSIT) {
                                    return failure((Double) args[1]);
                                }
                                Object result = invoke(method, real, args);
                                var hook = vanish.remove(target);
                                if (hook != null) {
                                    hook.run();
                                }
                                return result;
                            }
                            if (fault == Fault.VANISH_THEN_FAIL_REFUND && method.getName().equals("withdrawPlayer")) {
                                return failure((Double) args[1]);
                            }
                            return invoke(method, real, args);
                        });
                Bukkit.getServicesManager().register(Economy.class, proxy, c.plugin, ServicePriority.Highest);
            });
        }

        void uninstall(Ctx c) {
            c.run(() -> Bukkit.getServicesManager().unregister(Economy.class, proxy));
        }

        private static Object invoke(java.lang.reflect.Method method, Economy real, Object[] args) throws Throwable {
            try {
                return method.invoke(real, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        private static EconomyResponse failure(double amount) {
            return new EconomyResponse(amount, 0, EconomyResponse.ResponseType.FAILURE, "probe injected failure");
        }
    }

    /** SHKTown 로그를 모은다. */
    private static final class Logs extends Handler {
        final List<LogRecord> records = java.util.Collections.synchronizedList(new ArrayList<>());

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        boolean has(Level level, String... fragments) {
            synchronized (records) {
                return records.stream().anyMatch(r -> r.getLevel().equals(level)
                        && java.util.Arrays.stream(fragments).allMatch(f -> r.getMessage() != null && r.getMessage().contains(f)));
            }
        }
    }

    static String run(Ctx c) {
        var injector = new Injector();
        var logs = new Logs();
        var core = c.main(() -> Bukkit.getPluginManager().getPlugin("SHKTown").getLogger());
        core.addHandler(logs);
        pawnButtons(c);
        injector.install(c);
        try {
            store(c, injector, logs);
            pawn(c, injector, logs);
            trade(c, injector, logs);
        } finally {
            injector.uninstall(c);
            core.removeHandler(logs);
        }
        return "stop";
    }

    private static void click(Ctx c, Bot bot, int raw) {
        c.run(() -> {
            var view = bot.player().getOpenInventory();
            int top = view.getTopInventory().getSize();
            Bukkit.getPluginManager().callEvent(new InventoryClickEvent(view,
                    raw < top ? InventoryType.SlotType.CONTAINER : InventoryType.SlotType.QUICKBAR, raw,
                    ClickType.LEFT, InventoryAction.PICKUP_ALL));
        });
    }

    // ---------- 편의점 매입 (StoreBuyback) ----------

    /** 가방 0번 칸의 원목 10개를 편의점 매입 화면에서 고르고 확인한다 (L-1과 같은 조작). */
    private static void storeSell(Ctx c, Bot bot) {
        c.clearInventory(bot);
        c.run(() -> bot.player().getInventory().setItem(0, Ctx.item(LOG_E, 10)));
        c.console("shkstore sell " + bot.name);
        c.await(() -> c.main(() -> bot.player().getOpenInventory().getTopInventory().getSize() == 9), T);
        click(c, bot, 36);
        click(c, bot, 4);
        c.ticks(10);
    }

    private static void store(Ctx c, Injector injector, Logs logs) {
        var bot = c.join("df_store");
        c.scenario("DF-store-deposit", REFS, () -> {
            c.setBalance(bot, 1_000);
            injector.faults.put(bot.id, Fault.FAIL_DEPOSIT);
            storeSell(c, bot);
            injector.faults.remove(bot.id);
            boolean kept = c.count(bot, LOG_E) == 10;
            boolean unpaid = c.balance(bot) == 1_000;
            boolean warned = logs.has(Level.WARNING, "[편의점] 매입 대금 지급 실패", bot.id.toString());
            c.check("DF-store-deposit", REFS, kept && unpaid && warned,
                    "원목 유지=" + kept + "(" + c.count(bot, LOG_E) + ") 잔액 유지=" + unpaid + "(" + c.balance(bot) + ") WARNING=" + warned);
            c.run(() -> bot.player().closeInventory());
        });
        c.scenario("DF-store-refund", REFS, () -> {
            c.setBalance(bot, 1_000);
            injector.faults.put(bot.id, Fault.VANISH_THEN_FAIL_REFUND);
            // 입금 직후 그 칸이 바뀐다 (같은 틱 변경 모사) → 코드는 입금을 되돌리려 하고, 되돌리기 출금이 실패한다.
            injector.vanish.put(bot.id, () -> bot.player().getInventory().setItem(0, null));
            storeSell(c, bot);
            injector.faults.remove(bot.id);
            injector.vanish.remove(bot.id);
            boolean severe = logs.has(Level.SEVERE, "[편의점] 회수 실패 뒤 입금 되돌리기 실패", bot.id.toString());
            c.check("DF-store-refund", REFS, severe,
                    "SEVERE=" + severe + " 잔액=" + c.balance(bot) + " 원목=" + c.count(bot, LOG_E));
            c.run(() -> bot.player().closeInventory());
        });
    }

    // ---------- 전당포 판매 (Pawnshop → PawnDesk.sell) ----------

    /**
     * 전당포를 열고 판매 화면에서 건전지 칸을 찾아 한 번 누른다. 칸 순서는 가정하지 않는다(20261216-171233: 0번 칸이 다른 품목이라
     * "물건이 부족"). 실패 원인을 가릴 수 있게 각 단계의 화면을 돌려준다.
     */
    private static String pawnSell(Ctx c, Bot bot) {
        bot.messages.clear();
        c.console("shkpawn open " + bot.name);
        boolean opened = c.await(() -> c.main(() -> bot.player().getOpenInventory().getTopInventory().getSize() == 27), T);
        String main = c.main(() -> describe(bot));
        click(c, bot, 10);
        c.ticks(2);
        String sell = c.main(() -> describe(bot));
        int slot = c.main(() -> {
            var top = bot.player().getOpenInventory().getTopInventory();
            for (int i = 0; i < top.getSize(); i++) {
                var stack = top.getItem(i);
                var key = stack == null || stack.isEmpty() ? null : CraftEngineItems.getCustomItemId(stack);
                if (key != null && key.toString().equals(BATTERY)) {
                    return i;
                }
            }
            return -1;
        });
        if (slot >= 0) {
            click(c, bot, slot);
            c.ticks(10);
        }
        return "열림=" + opened + " 첫화면[" + main + "] 판매화면[" + sell + "] 건전지 칸=" + slot + " 안내=" + bot.messages;
    }

    /** 열린 화면의 종류·크기·0번 칸 아이템. */
    private static String describe(Bot bot) {
        var view = bot.player().getOpenInventory();
        var top = view.getTopInventory();
        var first = top.getSize() > 0 ? top.getItem(0) : null;
        return view.getType() + "/" + top.getSize() + " holder=" + (top.getHolder() == null ? null : top.getHolder().getClass().getSimpleName())
                + " 0번=" + (first == null ? null : first.getType());
    }

    /** 전당포 창의 단추: 네 화면과 뒤로, 돋보기 구매, 감정 라이센스 구매, 대리 감정의 물건 고르기와 시작과 뒤로. */
    private static void pawnButtons(Ctx c) {
        var bot = c.join("df_pawnbtn");
        c.scenario("DF-pawn-buttons", "POL-096", () -> {
            c.clearInventory(bot);
            c.setBalance(bot, 10_000);
            c.console("shkpawn open " + bot.name);
            boolean opened = c.await(() -> c.main(() -> pawnTitle(bot).contains("전당포")), T);
            var pages = new ArrayList<String>();
            for (int slot : new int[] {10, 12, 14, 16}) {
                click(c, bot, slot);
                c.ticks(3);
                var page = c.main(() -> pawnTitle(bot).strip());
                click(c, bot, slot == 12 ? 53 : 26);
                c.ticks(3);
                pages.add(page + ">" + c.main(() -> pawnTitle(bot).strip()));
            }
            c.check("DF-pawn-pages", "POL-096", opened && pages.equals(List.of("전당포, 판매>전당포", "전당포, 뒷거래>전당포",
                    "전당포, 대리 감정>전당포", "전당포, 구매>전당포")), pages.toString());

            click(c, bot, 16);
            c.ticks(3);
            click(c, bot, 11);
            boolean bought = c.await(() -> c.count(bot, MAGNIFIER) == 5 && c.balance(bot) == 9_000, T);
            c.setBalance(bot, 100);
            c.ticks(20);
            int from = bot.messages.size();
            click(c, bot, 11);
            c.ticks(20);
            var poor = List.copyOf(bot.messages.subList(Math.min(from, bot.messages.size()), bot.messages.size()));
            boolean refused = c.count(bot, MAGNIFIER) == 5 && c.balance(bot) == 100
                    && poor.stream().anyMatch(line -> line.contains("돈이 부족합니다"));
            c.check("DF-pawn-magnifier", "POL-096", bought && refused, "구매=" + bought + " 돈이 모자랄 때=" + poor);

            from = bot.messages.size();
            click(c, bot, 15);
            c.ticks(40);
            var license = List.copyOf(bot.messages.subList(Math.min(from, bot.messages.size()), bot.messages.size()));
            c.check("DF-pawn-license", "POL-096", !license.isEmpty() && c.balance(bot) == 100
                    && license.stream().noneMatch(line -> line.contains("구매했습니다")), "조건이 모자란 라이센스 구매=" + license);

            c.setBalance(bot, 10_000);
            c.console("shkpawn open " + bot.name);
            c.await(() -> c.main(() -> pawnTitle(bot).contains("전당포")), T);
            click(c, bot, 14);
            c.ticks(3);
            from = bot.messages.size();
            click(c, bot, 16); // 감정할 물건 없이 시작
            c.ticks(10);
            var unpicked = List.copyOf(bot.messages.subList(Math.min(from, bot.messages.size()), bot.messages.size()));
            boolean asked = c.balance(bot) == 10_000 && unpicked.stream().anyMatch(line -> line.contains("골라 주세요"));
            c.give(bot, BAG, 1);
            click(c, bot, 26);
            c.ticks(3);
            click(c, bot, 14);
            c.ticks(3);
            click(c, bot, 10);
            c.ticks(3);
            click(c, bot, 16);
            boolean paid = c.await(() -> c.balance(bot) == 9_500, T);
            click(c, bot, 26); // 진행 중 뒤로: 취소하고 돌려받는다
            boolean refunded = c.await(() -> c.balance(bot) == 10_000, T) && c.count(bot, BAG) == 1 && c.count(bot, MAGNIFIER) == 5;
            c.check("DF-pawn-cancel", "POL-096", asked && paid && refunded, "물건 없이 시작=" + unpicked + " 결제=" + paid
                    + " 진행 중 뒤로 환불=" + refunded + " 잔액=" + c.balance(bot));

            c.ticks(10);
            click(c, bot, 14);
            c.ticks(3);
            click(c, bot, 10);
            c.ticks(3);
            from = bot.messages.size();
            click(c, bot, 16);
            int start = from;
            boolean judged = c.await(() -> bot.messages.subList(Math.min(start, bot.messages.size()), bot.messages.size()).stream()
                    .anyMatch(line -> line.contains("성공") || line.contains("실패")), 15_000);
            c.ticks(10);
            c.check("DF-pawn-appraise", "POL-096", judged && c.balance(bot) == 9_500, "결과=" + List.copyOf(bot.messages.subList(
                    Math.min(from, bot.messages.size()), bot.messages.size())) + " 잔액=" + c.balance(bot) + " 물건=" + c.count(bot, BAG)
                    + " 돋보기=" + c.count(bot, MAGNIFIER));
            c.run(() -> bot.player().closeInventory());
            c.clearInventory(bot);
        });
        c.run(bot::quit);
    }

    private static String pawnTitle(Bot bot) {
        return EquipmentPhases.titleNow(bot);
    }

    private static void pawn(Ctx c, Injector injector, Logs logs) {
        var bot = c.join("df_pawn");
        c.scenario("DF-pawn-deposit", REFS, () -> {
            c.clearInventory(bot);
            c.give(bot, BATTERY, 2);
            c.setBalance(bot, 1_000);
            // 정상 판매 한 번으로 경로가 열려 있는지 먼저 본다 (pawnshop.enabled, 품목 로드). 1개 남는다.
            String trace = pawnSell(c, bot);
            int afterFirst = c.count(bot, BATTERY);
            double paidFirst = c.balance(bot);
            boolean baseline = afterFirst == 1 && paidFirst == 1_000 + BATTERY_PRICE;
            c.run(() -> bot.player().closeInventory());
            c.setBalance(bot, 1_000);
            injector.faults.put(bot.id, Fault.FAIL_DEPOSIT);
            pawnSell(c, bot);
            injector.faults.remove(bot.id);
            boolean kept = c.count(bot, BATTERY) == 1;
            boolean unpaid = c.balance(bot) == 1_000;
            boolean warned = logs.has(Level.WARNING, "[전당포] 지급 실패(회수하지 않음)", bot.id.toString());
            c.check("DF-pawn-deposit", REFS, baseline && kept && unpaid && warned,
                    "정상 판매 확인=" + baseline + " 건전지 유지=" + kept + " 잔액 유지=" + unpaid + "(" + c.balance(bot) + ") WARNING=" + warned
                            + (baseline ? "" : " | 정상 판매 뒤 건전지 " + afterFirst + "개 잔액 " + paidFirst + ", " + trace));
            c.run(() -> bot.player().closeInventory());
        });
        c.scenario("DF-pawn-refund", REFS, () -> {
            c.clearInventory(bot);
            c.give(bot, BATTERY, 1);
            c.setBalance(bot, 1_000);
            injector.faults.put(bot.id, Fault.VANISH_THEN_FAIL_REFUND);
            injector.vanish.put(bot.id, () -> bot.player().getInventory().clear());
            pawnSell(c, bot);
            injector.faults.remove(bot.id);
            injector.vanish.remove(bot.id);
            boolean severe = logs.has(Level.SEVERE, "[전당포] 회수 실패 뒤 지급 되돌리기 실패", bot.id.toString());
            c.check("DF-pawn-refund", REFS, severe, "SEVERE=" + severe + " 잔액=" + c.balance(bot));
            c.run(() -> bot.player().closeInventory());
        });
    }

    // ---------- 직업 교환 현금 (LivingJobCommands.trade) ----------

    private static void trade(Ctx c, Injector injector, Logs logs) {
        var bot = c.join("df_trade");
        c.console("shktown-tutorial-complete " + bot.id);
        c.await(() -> c.coreScalar("SELECT COUNT(*) FROM life_license_progress WHERE player_uuid = ?",
                bot.id.toString()) == 3, T);
        String command = MINING.name() + "교환 " + MINING.exMoney();
        c.scenario("DF-trade-deposit", REFS, () -> {
            c.clearInventory(bot);
            c.give(bot, MINING.exMoneyItem(), MINING.exMoneyAmount());
            c.setBalance(bot, 1_000);
            injector.faults.put(bot.id, Fault.FAIL_DEPOSIT);
            var said = c.commandAny(bot, command, T, "실패", "교환했");
            injector.faults.remove(bot.id);
            boolean kept = c.count(bot, MINING.exMoneyItem()) == MINING.exMoneyAmount();
            boolean unpaid = c.balance(bot) == 1_000;
            c.check("DF-trade-deposit", REFS, kept && unpaid && !Ctx.has(said, "교환했"),
                    "재료 유지=" + kept + " 잔액 유지=" + unpaid + "(" + c.balance(bot) + ") 응답=" + said);
        });
        c.scenario("DF-trade-refund", REFS, () -> {
            c.clearInventory(bot);
            c.give(bot, MINING.exMoneyItem(), MINING.exMoneyAmount());
            c.setBalance(bot, 1_000);
            injector.faults.put(bot.id, Fault.VANISH_THEN_FAIL_REFUND);
            injector.vanish.put(bot.id, () -> bot.player().getInventory().clear());
            var said = c.commandAny(bot, command, T, "부족", "교환했");
            injector.faults.remove(bot.id);
            injector.vanish.remove(bot.id);
            boolean severe = logs.has(Level.SEVERE, "재료 회수 실패 뒤 입금 되돌리기 실패", bot.id.toString());
            c.check("DF-trade-refund", REFS, severe, "SEVERE=" + severe + " 잔액=" + c.balance(bot) + " 응답=" + said);
        });
    }
}
