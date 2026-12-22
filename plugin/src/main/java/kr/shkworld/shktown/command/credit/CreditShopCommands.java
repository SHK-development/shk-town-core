package kr.shkworld.shktown.command.credit;

import kr.shkworld.shktown.config.ServerYaml;
import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.core.credit.CreditProduct;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.gift.GiftStorage;
import kr.shkworld.shktown.service.credit.CreditShop;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /크레딧상점}: 폰 크레딧 앱 CD 상점 (크레딧 기획서 §3.다·마·사, PM ③ 2026-12-17). 프리미엄 구매와 같은 2단계 확인:
 * {@code /크레딧상점 <상품>}이 가격·잔액을 보여 주고, 30초 안의 {@code /크레딧상점 <상품> 확인}으로 산다.
 * {@code /크레딧상점 <상품> 조용히}는 채팅 없이 확인 대기만 만든다(폰 메뉴가 자체 확인 화면을 띄울 때, UI/UX·QA 2026-12-22).
 * 이미 있는 CD 상품(프리미엄 {@code /프리미엄 구매}, 전문 라이센스 슬롯 {@code /전문라이센스 슬롯확장}, 창고 확장)은 각자의 명령을 쓴다.
 *
 * <p>값 ({@code %shktown_creditshop_...%}): {@code creditshop_count}, {@code creditshop_<n>_key|name|price|amount|state}(n은 1부터),
 * {@code creditshop_<상품 ID>_name|price|amount|state}. 잔액은 {@code credit_balance}(3초 캐시). state는 {@code on_sale | coming_soon}(판매 꺼짐, 화면은 "준비 중").
 */
public final class CreditShopCommands implements CommandExecutor, Listener {
    private static final long CONFIRM_MILLIS = 30_000;
    /** 아이템화 전 설정이 쓰던 종류 이름. 도전권 아이템 상품으로 읽는다. */
    private static final String LEGACY_PASSES_KIND = "SLAUGHTER_PASSES";
    /** 마지막 인자: 채팅 없이 확인 대기만 만든다. 프리미엄·슬롯확장 명령도 같은 낱말을 쓴다. */
    public static final String QUIET = "조용히";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 확인 화면에서 본 상품. 그사이 가격·수량이 바뀌었으면 다시 확인받는다. */
    private record Pending(CreditProduct product, String token, long until) {}

    private record Balance(long amount, long readAt) {}

    private static final long FRESH_MILLIS = 3_000;

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final CreditShop shop;
    private final Messages messages;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Balance> balances = new ConcurrentHashMap<>();
    private final Set<UUID> reading = ConcurrentHashMap.newKeySet();

    CreditShopCommands(JavaPlugin plugin, PlayerTasks tasks, CreditShop shop, Messages messages) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.shop = shop;
        this.messages = messages;
    }

    /** 테이블을 준비하고 명령을 켠다. 설정 {@code credit-shop.products}가 잘못되면 기본 상품을 쓰고 경고한다. */
    public static CreditShopCommands start(JavaPlugin plugin, DataSource database, Messages messages)
            throws IOException, SQLException {
        var credits = new CreditStorage();
        credits.initialize(database);
        var gifts = new GiftStorage();
        gifts.initialize(database);
        var shop = new CreditShop(database, credits, gifts, products(plugin));
        var commands = new CreditShopCommands(plugin, new PlayerTasks(plugin, database), shop, messages);
        Objects.requireNonNull(plugin.getCommand("크레딧상점"), "plugin.yml에 없는 명령: 크레딧상점").setExecutor(commands);
        plugin.getServer().getPluginManager().registerEvents(commands, plugin);
        return commands;
    }

    /** config.yml 다시 읽기. 잘못된 상품이 있으면 예외이고 팔던 상품을 그대로 쓴다. */
    public LiveConfigs.Change prepareReload(ConfigurationSection config) {
        var section = ServerYaml.sectionOrDefault(config, "credit-shop.products");
        var products = CreditShop.checked(section == null ? CreditProduct.defaults() : parse(section));
        return LiveConfigs.Change.of(() -> shop.products(products));
    }

    /** 설정 상품 목록. 섹션이 없거나 하나라도 잘못되면 기획서 기본값. */
    static List<CreditProduct> products(JavaPlugin plugin) {
        var section = ServerYaml.sectionOrDefault(plugin.getConfig(), "credit-shop.products");
        if (section == null) {
            return CreditProduct.defaults();
        }
        try {
            return parse(section);
        } catch (RuntimeException e) {
            plugin.getLogger().warning("credit-shop.products가 올바르지 않아 기본 상품을 씁니다: " + e.getMessage());
            return CreditProduct.defaults();
        }
    }

    static List<CreditProduct> parse(ConfigurationSection section) {
        var list = new ArrayList<CreditProduct>();
        for (var key : section.getKeys(false)) {
            var product = section.getConfigurationSection(key);
            if (product == null) {
                throw new IllegalArgumentException("상품 설정이 아닙니다: " + key);
            }
            var kind = product.getString("kind", "ITEM").toUpperCase(Locale.ROOT);
            var item = product.getString("item", "");
            if (kind.equals(LEGACY_PASSES_KIND)) {
                // 아이템화 전 설정 호환 (SLTITEM-REQ-006): 도전권 상품은 같은 아이템을 선물함으로 보낸다
                item = CreditProduct.SLAUGHTER_EXTRA_TICKET;
            } else if (!kind.equals("ITEM")) {
                throw new IllegalArgumentException("알 수 없는 상품 종류 " + kind + ": " + key);
            }
            list.add(new CreditProduct(key, product.getString("name", ""), product.getLong("price-cd", 0), item,
                    product.getInt("amount", 0), product.getBoolean("on-sale", true)));
        }
        if (list.isEmpty()) {
            throw new IllegalArgumentException("상품이 없습니다");
        }
        return list;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (args.length == 0) {
            list(player);
            return true;
        }
        boolean confirm = args.length >= 2 && args[args.length - 1].equals("확인");
        boolean quiet = args.length >= 2 && args[args.length - 1].equals(QUIET);
        var name = String.join("", java.util.Arrays.copyOf(args, confirm || quiet ? args.length - 1 : args.length));
        var product = shop.product(name);
        if (product.isEmpty()) {
            messages.send(player, "credit-shop.unknown");
            return true;
        }
        if (confirm) {
            buy(player, product.get());
        } else if (quiet) {
            quietQuote(player, product.get());
        } else {
            quote(player, product.get());
        }
        return true;
    }

    private void list(Player player) {
        var id = player.getUniqueId();
        tasks.runSelfConnecting(id, () -> shop.balance(id), balance -> {
            messages.send(player, "credit-shop.header", "balance", number(balance));
            for (var product : shop.products()) {
                messages.send(player, product.onSale() ? "credit-shop.line" : "credit-shop.line-soon",
                        "name", product.name(), "price", number(product.price()), "key", product.key());
            }
            messages.send(player, "credit-shop.others");
        }, () -> messages.send(player, "credit-shop.unavailable"));
    }

    private void quote(Player player, CreditProduct product) {
        if (!product.onSale()) {
            messages.send(player, "credit-shop.not-on-sale", "name", product.name());
            return;
        }
        var id = player.getUniqueId();
        tasks.runSelfConnecting(id, () -> shop.balance(id), balance -> {
            var token = HexFormat.of().formatHex(bytes());
            pending.put(id, new Pending(product, token, System.currentTimeMillis() + CONFIRM_MILLIS));
            messages.send(player, "credit-shop.confirm", "name", product.name(), "price", number(product.price()),
                    "balance", number(balance), "key", product.key());
        }, () -> messages.send(player, "credit-shop.unavailable"));
    }

    /** 잔액·가격은 폰 화면이 보여 주므로 DB를 읽지 않고 확인 대기만 만든다. 판매 꺼짐은 알린다(확인해도 살 수 없다). */
    private void quietQuote(Player player, CreditProduct product) {
        if (!product.onSale()) {
            messages.send(player, "credit-shop.not-on-sale", "name", product.name());
            return;
        }
        pending.put(player.getUniqueId(), new Pending(product, HexFormat.of().formatHex(bytes()),
                System.currentTimeMillis() + CONFIRM_MILLIS));
    }

    /** 테스트용: 확인 대기 중인 상품 ID(시간이 지났어도), 없으면 null. */
    String pendingKey(UUID player) {
        var quoted = pending.get(player);
        return quoted == null ? null : quoted.product().key();
    }

    private static byte[] bytes() {
        var bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private void buy(Player player, CreditProduct product) {
        var id = player.getUniqueId();
        var quoted = pending.get(id);
        if (quoted == null || !quoted.product().equals(product) || quoted.until() < System.currentTimeMillis()) {
            messages.send(player, "credit-shop.expired", "key", product.key());
            return;
        }
        pending.remove(id);
        long now = System.currentTimeMillis();
        tasks.runSelfConnecting(id, () -> shop.buy(id, product, quoted.token(), now), outcome -> {
            balances.put(id, new Balance(outcome.balance(), System.currentTimeMillis()));
            switch (outcome.result()) {
                case PURCHASED -> {
                    plugin.getLogger().info("크레딧 상점 구매: " + id + " " + product.key() + " -" + product.price()
                            + "CD (ref shop:" + product.key() + ":" + quoted.token() + ")");
                    messages.send(player, "credit-shop.purchased-item", "name", product.name(),
                            "balance", number(outcome.balance()));
                }
                case INSUFFICIENT -> messages.send(player, "credit-shop.insufficient",
                        "price", number(product.price()), "balance", number(outcome.balance()));
                case DUPLICATE -> messages.send(player, "credit-shop.duplicate", "key", product.key());
                case NOT_ON_SALE -> messages.send(player, "credit-shop.not-on-sale", "name", product.name());
            }
        }, () -> messages.send(player, "credit-shop.unavailable"));
    }

    /** 폰 크레딧 앱 값. params 전체 ({@code creditshop_...}, {@code credit_balance}). 모르는 키는 null. */
    public String placeholder(OfflinePlayer player, String params) {
        if (params.equals("credit_balance")) {
            return balance(player.getUniqueId());
        }
        if (!params.startsWith("creditshop_")) {
            return null;
        }
        var key = params.substring("creditshop_".length());
        if (key.equals("count")) {
            return String.valueOf(shop.products().size());
        }
        int split = key.lastIndexOf('_');
        if (split < 1) {
            return null;
        }
        var target = key.substring(0, split);
        var field = key.substring(split + 1);
        CreditProduct product;
        if (target.matches("\\d+")) {
            int index = Integer.parseInt(target) - 1;
            if (index < 0 || index >= shop.products().size()) {
                return "";
            }
            product = shop.products().get(index);
        } else {
            product = shop.products().stream().filter(p -> p.key().equals(target)).findFirst().orElse(null);
            if (product == null) {
                return null;
            }
        }
        return switch (field) {
            case "key" -> product.key();
            case "name" -> product.name();
            case "price" -> number(product.price());
            case "amount" -> String.valueOf(product.amount());
            case "state" -> product.onSale() ? "on_sale" : "coming_soon";
            default -> null;
        };
    }

    /** 아직 읽지 못했으면 빈 값. */
    private String balance(UUID id) {
        var cached = balances.get(id);
        if (cached == null || System.currentTimeMillis() - cached.readAt() > FRESH_MILLIS) {
            refreshBalance(id);
        }
        return cached == null ? "" : number(cached.amount());
    }

    private void refreshBalance(UUID id) {
        if (!plugin.getServer().isPrimaryThread()) {
            // PlaceholderAPI를 비동기로 부르는 플러그인(HUD 등)도 있다. 읽기 예약은 메인 스레드에서 한다.
            plugin.getServer().getScheduler().runTask(plugin, () -> refreshBalance(id));
            return;
        }
        if (plugin.getServer().getPlayer(id) == null || !reading.add(id)) {
            return;
        }
        try {
            tasks.runSelfConnecting(id, () -> shop.balance(id), amount -> {
                reading.remove(id);
                if (plugin.getServer().getPlayer(id) != null) {
                    balances.put(id, new Balance(amount, System.currentTimeMillis()));
                }
            }, () -> reading.remove(id));
        } catch (RuntimeException e) {
            reading.remove(id);
            throw e;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        balances.remove(event.getPlayer().getUniqueId());
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }
}
