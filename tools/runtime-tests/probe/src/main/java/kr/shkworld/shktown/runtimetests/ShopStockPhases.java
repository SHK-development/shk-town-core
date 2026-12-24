package kr.shkworld.shktown.runtimetests;

import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.LUMBER_E;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.ph;
import static kr.shkworld.shktown.runtimetests.WorkbenchPhases.sql;

import java.sql.SQLException;
import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;

/**
 * Core에 통합한 재고 상점(구 SHKShopStock)과 시세 이력. 샌드박스 설정: 목재 상점의 실제 가격식, 재고 상한 60,
 * 이력 주기 1분, 24시간 전 시드 기록(A: 구매 8000·판매 7200·재고 10).
 *
 * <ul>
 *   <li>{@code shop-stock}: 접속자 0명 기록, 공통 시세, 상한·거래 결과, 두 번째 기록, 이력 저장 실패 시 거래 유지.</li>
 *   <li>{@code shop-stock-legacy}: 구 JAR가 함께 있으면 Core 기능을 켜지 않고 구 플러그인이 계속 동작.</li>
 * </ul>
 */
final class ShopStockPhases {
    static final String REFS = "market.md 재고 상점·시세 이력";
    private static final String A = "_shk_woodworking_A";
    private static final String B = "_shk_woodworking_B";
    private static final String TABLE = "shop_price_history";

    private ShopStockPhases() {}

    static String run(Ctx c) {
        return c.phase.equals("shop-stock-legacy") ? legacy(c) : stock(c);
    }

    /** DB 조회가 섞인 조건은 메인 스레드를 막지 않게 프로브 스레드에서 기다린다. */
    private static boolean waitFor(Ctx c, BooleanSupplier condition, long timeoutMillis) {
        long end = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) {
                return true;
            }
            c.sleep(1000);
        }
        return condition.getAsBoolean();
    }

    /** 마지막 기록 시각의 상품별 {@code 상품:구매/판매/재고}. */
    private static String latest(Ctx c) {
        try (var con = c.core()) {
            return Ctx.text(con, "SELECT GROUP_CONCAT(CONCAT(product_id, ':', IFNULL(buy_price, 'null'), '/', "
                    + "IFNULL(sell_price, 'null'), '/', stock) ORDER BY product_id SEPARATOR ' ') FROM " + TABLE
                    + " WHERE recorded_at = (SELECT MAX(recorded_at) FROM " + TABLE + ")");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String shop(Ctx c, Bot bot, String key) {
        return ph(c, bot, "shkshop_" + key);
    }

    /** 화면의 버튼 상태를 정하는 값: 차단, 구매 가능(재고), 판매 가능(보유), 모두 판매 수량. */
    private static String buttons(Ctx c, Bot bot, String item) {
        return shop(c, bot, "blocked" + item) + " " + shop(c, bot, "canbuy" + item) + " "
                + shop(c, bot, "cansell" + item) + " " + shop(c, bot, "sellallamount" + item);
    }

    private static String trade(Ctx c, Bot bot, String action, int quantity) {
        c.console("shkshoptrade " + bot.name + " " + action + " shk_woodworking A " + quantity);
        return shop(c, bot, "result_state") + " " + shop(c, bot, "result_amount") + " " + shop(c, bot, "result_money");
    }

    private static String stock(Ctx c) {
        long started = System.currentTimeMillis();

        c.scenario("SS-nobody", REFS, () -> {
            boolean recorded = waitFor(c, () -> c.coreScalar("SELECT COUNT(*) FROM " + TABLE + " WHERE recorded_at > ?",
                    started - 60_000) > 0, 120_000);
            int online = c.main(() -> Bukkit.getOnlinePlayers().size());
            String rows = recorded ? latest(c) : "";
            c.check("SS-nobody", "접속자 0명 기록", online == 0 && rows != null && !rows.contains("null")
                            && rows.startsWith("A:9000.00/8100.00/0 B:27000.00/24300.00/0 C:"),
                    "접속자=" + online + " 기록=" + rows);
        });

        var p = c.join("ss_bot");
        c.clearInventory(p);
        c.setBalance(p, 0);

        c.scenario("SS-common", REFS, () -> {
            boolean published = waitFor(c, () -> !shop(c, p, "trend-buy" + A).equals("pending"), 15_000);
            var now = shop(c, p, "buy" + A) + " " + shop(c, p, "sell" + A) + " " + shop(c, p, "stock" + A);
            var change = shop(c, p, "change-buy" + A) + " " + shop(c, p, "change-stock" + A) + " "
                    + shop(c, p, "trend-buy" + A) + " " + shop(c, p, "hist-stock-24h-23" + A);
            c.check("SS-common", "화면 시세 = 기록 시세, 24시간 변화", published && now.equals("9,000원 8,100원 0")
                    && change.equals("+1,000원 -10 up 0"), "현재=[" + now + "] 이력=[" + change + "]");
        });

        c.scenario("SS-trade", REFS, () -> {
            c.give(p, LUMBER_E, 62);
            var sold = trade(c, p, "sell", 62);
            var capped = shop(c, p, "stock" + A);
            int left = c.count(p, LUMBER_E);
            c.setBalance(p, 20_000);
            var bought = trade(c, p, "buy", 1);
            var after = shop(c, p, "stock" + A);
            c.console("shkshopqty " + p.name + " 10");
            var qty = shop(c, p, "qty") + " " + shop(c, p, "owned" + A);
            // 대량 판매는 가격 구간 단위로 나눠 합산한다 (POLICIES-POL-090, OPEN-003): price-mode ALL은 한 개씩 카운터를 올려 계산한다.
            // 재고 0에서 62개: 0~49번째 8,100원 x 50 + 50~61번째 8,027원 x 12 = 501,324원 (한 가격 x 62였다면 502,200원).
            // 재고 상한(60)을 넘은 2개도 대금을 그대로 받는다 (OPEN-002, 재고만 상한에서 잘린다).
            c.check("SS-trade", "shkshoptrade·재고 상한 60·구간 합산", sold.equals("sold 62 501,324원") && capped.equals("60") && left == 0
                            && bought.equals("bought 1 8,919원") && after.equals("59") && c.balance(p) == 11_081
                            && qty.equals("10 1"),
                    "판매=[" + sold + "] 상한 후 재고=" + capped + " 남은 목재=" + left + " 구매=[" + bought + "] 재고=" + after
                            + " 잔액=" + c.balance(p) + " 수량·보유=" + qty);
        });

        c.scenario("SS-oversell", REFS, () -> {
            // 실플레이 QA: 10개 보유에 30개 판매를 고르면 화면에 30개 가격이 보였다. 실행은 서버가 보유량으로 다시 막아야 한다.
            c.clearInventory(p);
            c.give(p, LUMBER_E, 10);
            c.setBalance(p, 0);
            var stockBefore = shop(c, p, "stock" + A);
            var result = trade(c, p, "sell", 30);
            int left = c.count(p, LUMBER_E);
            var stockAfter = shop(c, p, "stock" + A);
            c.check("SS-oversell", "보유량 초과 판매 거부", !result.startsWith("sold") && left == 10 && c.balance(p) == 0
                            && stockAfter.equals(stockBefore),
                    "결과=[" + result + "] 남은 목재=" + left + " 잔액=" + c.balance(p) + " 재고=" + stockBefore + "→" + stockAfter);
            c.clearInventory(p);
        });

        c.scenario("SS-second", REFS, () -> {
            var op = c.join("ss_op", Phases.ADMIN_PERMS);
            c.run(() -> op.player().setOp(true));
            boolean recorded = waitFor(c, () -> latest(c).startsWith("A:8919.00/8027.00/59 B:27000.00/24300.00/0 "), 90_000);
            var shown = shop(c, p, "buy" + A) + " " + shop(c, p, "sell" + A);
            boolean published = waitFor(c, () -> shop(c, p, "change-stock" + A).equals("+49"), 15_000);
            var history = shop(c, p, "change-buy" + A) + " " + shop(c, p, "trend-sell" + A) + " "
                    + shop(c, p, "hist-stock-24h-23" + A) + " " + shop(c, p, "hist-buy-7d-23" + A);
            c.check("SS-second", "OP 접속 중에도 공통 시세", recorded && published && shown.equals("8,919원 8,027원")
                    && history.equals("+919원 up 59 8919"), "기록=" + latest(c) + " 화면=[" + shown + "] 이력=[" + history + "]");
            c.run(() -> op.player().setOp(false));
            c.run(op::quit);
        });

        c.scenario("SS-db-fail", REFS, () -> {
            sql(c, "RENAME TABLE " + TABLE + " TO " + TABLE + "_off");
            try {
                boolean warned = waitFor(c, () -> c.serverLog().contains("상점 시세 이력을 저장하지 못했"), 90_000);
                c.give(p, LUMBER_E, 1);
                var sold = trade(c, p, "sell", 1);
                var cached = shop(c, p, "change-stock" + A);
                c.check("SS-db-fail", "이력 저장 실패에도 거래 유지", warned && sold.startsWith("sold 1 ")
                        && cached.equals("+49"), "경고=" + warned + " 판매=[" + sold + "] 마지막 변화량=" + cached);
            } finally {
                sql(c, "RENAME TABLE " + TABLE + "_off TO " + TABLE);
            }
        });

        c.scenario("SS-sellall", REFS, () -> {
            c.clearInventory(p);
            var none = shop(c, p, "sellallamount" + A) + " " + shop(c, p, "sellalltotal" + A);
            c.give(p, LUMBER_E, 25);
            c.console("shkshopqty " + p.name + " 1");
            var before = shop(c, p, "stock" + A) + " " + c.count(p, LUMBER_E) + " " + c.balance(p);
            var amount = shop(c, p, "sellallamount" + A);
            var total = shop(c, p, "selltotal" + A);
            var all = shop(c, p, "sellalltotal" + A);
            c.console("shkshopqty " + p.name + " 25");
            var quote = shop(c, p, "selltotal" + A);
            var unchanged = shop(c, p, "stock" + A) + " " + c.count(p, LUMBER_E) + " " + c.balance(p);
            c.console("shkshoptrade " + p.name + " sellall shk_woodworking A");
            var sold = shop(c, p, "result_amount") + " " + shop(c, p, "result_money");
            c.check("SS-sellall", "모두 판매 예상 = 실제 결과, 조회는 거래 없음", none.equals("0 0원") && amount.equals("25")
                            && all.equals(quote) && !all.equals(total) && unchanged.equals(before)
                            && sold.equals("25 " + all),
                    "빈 보유=[" + none + "] 수량=" + amount + " 예상=" + all + " 견적(25)=" + quote + " 전/후=[" + before
                            + "]/[" + unchanged + "] 실제=[" + sold + "]");
        });

        // 독립 QA(후보 4): 구매 버튼은 잔액·가방 공간·선택 수량·재고까지 실제 거래 검증과 같은 판정이어야 한다.
        c.scenario("SS-buyblock", REFS, () -> {
            c.clearInventory(p);
            c.console("shkshopqty " + p.name + " 0");
            c.setBalance(p, 100_000);
            var noQty = shop(c, p, "canbuy" + A) + " " + shop(c, p, "buyblock" + A);
            c.console("shkshopqty " + p.name + " 1");
            var ok = shop(c, p, "canbuy" + A) + " " + shop(c, p, "buyblock" + A);
            var soldOut = shop(c, p, "canbuy" + B) + " " + shop(c, p, "buyblock" + B);
            // 잔액 0원: 버튼 꺼짐, 실제 거래도 실패
            c.setBalance(p, 0);
            var poor = shop(c, p, "canbuy" + A) + " " + shop(c, p, "buyblock" + A);
            var stockBefore = shop(c, p, "stock" + A);
            var poorBuy = trade(c, p, "buy", 1);
            // 가방 가득: 버튼 꺼짐, 실제 거래도 실패하고 돈이 빠지지 않는다
            c.setBalance(p, 100_000);
            c.run(() -> {
                var inventory = p.player().getInventory();
                for (int slot = 0; slot < inventory.getStorageContents().length; slot++) {
                    inventory.setItem(slot, new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIRT, 64));
                }
            });
            var full = shop(c, p, "canbuy" + A) + " " + shop(c, p, "buyblock" + A);
            var fullBuy = trade(c, p, "buy", 1);
            double fullBalance = c.balance(p);
            var stockAfter = shop(c, p, "stock" + A);
            c.clearInventory(p);
            c.check("SS-buyblock", "구매 버튼 = 실제 거래 가능 여부 (수량·재고·잔액·공간)", noQty.equals("no quantity")
                            && ok.equals("yes none") && soldOut.equals("no stock") && poor.equals("no money")
                            && !poorBuy.startsWith("bought") && full.equals("no space") && !fullBuy.startsWith("bought")
                            && fullBalance == 100_000 && stockAfter.equals(stockBefore),
                    "수량0=[" + noQty + "] 정상=[" + ok + "] 재고0=[" + soldOut + "] 잔액0=[" + poor + "] 잔액0 구매=[" + poorBuy
                            + "] 가방가득=[" + full + "] 가방가득 구매=[" + fullBuy + "] 잔액=" + fullBalance + " 재고 " + stockBefore
                            + "→" + stockAfter);
        });

        // 목록·카드 표지용 buyblock1 (UI 요청 2026-12-16): 선택 수량 0이어도 1개 기준으로 판정하고, 캐시(2초)를 쓰되
        // 잔액이 바뀌면 바로 다시 계산한다(거래·입출금 즉시 반영).
        c.scenario("SS-buyblock1", REFS + ", 목록 표지", () -> {
            c.clearInventory(p);
            c.console("shkshopqty " + p.name + " 0");
            c.setBalance(p, 100_000);
            var zeroQty = shop(c, p, "buyblock1" + A);
            var soldOut = shop(c, p, "buyblock1" + B);
            c.setBalance(p, 0);
            var poorNow = shop(c, p, "buyblock1" + A); // 2초 안이어도 잔액이 바뀌었으니 즉시 money
            c.setBalance(p, 100_000);
            var richNow = shop(c, p, "buyblock1" + A);
            c.check("SS-buyblock1", "수량 1 기준·잔액 변동 즉시 반영", zeroQty.equals("none") && soldOut.equals("stock")
                            && poorNow.equals("money") && richNow.equals("none"),
                    "수량0=[" + zeroQty + "] 재고0=[" + soldOut + "] 잔액0 직후=[" + poorNow + "] 잔액 복구 직후=[" + richNow + "]");
        });

        // 돈 + 재료 상품(고기 조리 A: 50원 + 생닭고기 1개, price-mode ALL)은 무엇이 모자란지 항목마다 판정한다 (UI/UX·QA L4-5)
        c.scenario("SS-buyblock-cost", REFS + ", 돈+재료 부족 구분", () -> {
            String cook = "_shk_slaughter_cooking_A";
            c.clearInventory(p);
            c.console("shkshopqty " + p.name + " 1");
            c.setBalance(p, 100_000);
            var richNoMeat = shop(c, p, "buyblock1" + cook);
            c.give(p, "shktown:slaughter_raw_chicken", 1);
            c.setBalance(p, 10);
            var poorWithMeat = shop(c, p, "buyblock1" + cook);
            c.setBalance(p, 100_000);
            var both = shop(c, p, "buyblock1" + cook);
            c.clearInventory(p);
            c.check("SS-buyblock-cost", "돈 충분+재료 0 → cost, 돈 부족+재료 보유 → money, 둘 다 있으면 none",
                    richNoMeat.equals("cost") && poorWithMeat.equals("money") && both.equals("none"),
                    "돈충분·재료없음=[" + richNoMeat + "] 돈부족·재료있음=[" + poorWithMeat + "] 둘다있음=[" + both + "]");
        });

        c.scenario("SS-blocked", REFS, () -> {
            c.clearInventory(p);
            c.setBalance(p, 100_000);
            c.give(p, LUMBER_E, 5);
            c.console("shkshopqty " + p.name + " 1");
            var normal = buttons(c, p, A);
            // 고른 수량이 보유량보다 많아도 판매할 물건은 있다. "보유 부족"은 화면이 owned와 비교해 보여 준다 (프리알파 41번).
            c.console("shkshopqty " + p.name + " 6");
            var overQty = buttons(c, p, A);
            c.console("shkshopqty " + p.name + " 1");
            c.clearInventory(p);
            var nothing = buttons(c, p, A);
            // B는 판매된 적이 없어 재고 0이다
            var soldOut = buttons(c, p, B);
            c.console("shkshopqty " + p.name + " 1");
            c.console("shkshoptrade " + p.name + " buy shk_woodworking B 1");
            var soldOutBuy = shop(c, p, "result_state");
            var soldOutBalance = c.balance(p);
            c.give(p, LUMBER_E, 5);
            c.console("shkmarket trip runtime-test SS-blocked");
            try {
                boolean tripped = waitFor(c, () -> shop(c, p, "blocked" + A).equals("yes"), 10_000);
                var blocked = buttons(c, p, A);
                var before = shop(c, p, "stock" + A) + " " + c.count(p, LUMBER_E) + " " + c.balance(p);
                var sell = trade(c, p, "sell", 1);
                var buy = trade(c, p, "buy", 1);
                c.console("shkshoptrade " + p.name + " sellall shk_woodworking A");
                var sellAll = shop(c, p, "result_state");
                var after = shop(c, p, "stock" + A) + " " + c.count(p, LUMBER_E) + " " + c.balance(p);
                c.check("SS-blocked", "정상·보유 0·재고 없음·거래 차단", normal.equals("no yes yes 5") && overQty.equals("no yes yes 5")
                                && nothing.equals("no yes no 0") && soldOut.equals("no no no 0")
                                && !soldOutBuy.equals("bought") && !soldOutBuy.equals("quantity") && soldOutBalance == 100_000
                                && tripped && blocked.equals("yes yes yes 0") && after.equals(before)
                                && !sell.startsWith("sold") && !buy.startsWith("bought") && !sellAll.equals("sold"),
                        "(blocked canbuy cansell sellallamount) 정상=[" + normal + "] 수량6=[" + overQty + "] 보유0=[" + nothing + "] 재고0=["
                                + soldOut + "] 재고0 구매=[" + soldOutBuy + " " + soldOutBalance + "] 차단=[" + blocked + "] 차단 중 판매=[" + sell
                                + "] 구매=[" + buy + "] 모두판매=" + sellAll + " 전/후=[" + before + "]/[" + after + "]");
            } finally {
                long version = c.coreScalar("SELECT version FROM market_breaker");
                c.console("shkmarket reset " + version + " runtime-test SS-blocked 해제");
                boolean restored = waitFor(c, () -> shop(c, p, "blocked" + A).equals("no"), 10_000);
                c.check("SS-unblocked", "차단 해제 후 정상", restored && buttons(c, p, A).startsWith("no "),
                        "해제=" + restored + " " + buttons(c, p, A));
            }
        });

        c.scenario("SS-log", REFS, () -> {
            var log = c.serverLog();
            c.check("SS-log", "기동 로그", log.contains("UltimateShop 재고 상한 처리를 활성화했")
                    && log.contains("상점 시세 이력 기록을 시작") && !log.contains("함께 설치되어"), "활성화·이력 시작 로그");
        });

        c.clearInventory(p);
        return "stop";
    }

    private static String legacy(Ctx c) {
        var p = c.join("ss_bot");
        c.clearInventory(p);
        c.setBalance(p, 0);

        c.scenario("SS-legacy-off", REFS, () -> {
            var log = c.serverLog();
            long table = c.coreScalar("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() "
                    + "AND table_name = ?", TABLE);
            c.check("SS-legacy-off", "중복 활성화 방지", log.contains("SHKShopStock 플러그인이 함께 설치되어")
                            && !log.contains("[SHKTown] UltimateShop 재고 상한 처리를 활성화")
                            && !log.contains("상점 시세 이력 기록을 시작") && table == 0,
                    "SEVERE 로그, 이력 테이블=" + table);
        });

        c.scenario("SS-legacy-trade", REFS, () -> {
            c.give(p, LUMBER_E, 62);
            var sold = trade(c, p, "sell", 62);
            var capped = shop(c, p, "stock" + A);
            c.console("shkshopqty " + p.name + " 5");
            var qty = shop(c, p, "qty");
            c.check("SS-legacy-trade", "구 플러그인 명령·상한 유지", sold.startsWith("sold 62 ") && capped.equals("60")
                    && qty.equals("5"), "판매=[" + sold + "] 재고=" + capped + " 수량=" + qty);
        });

        c.clearInventory(p);
        return "stop";
    }
}
