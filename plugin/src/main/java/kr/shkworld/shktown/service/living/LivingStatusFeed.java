package kr.shkworld.shktown.service.living;

import java.util.UUID;
import java.util.logging.Level;
import javax.sql.DataSource;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.living.slaughter.SlaughterEntryPlan;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** {@link LivingStatus}를 {@link StatusCache}로 감싸 서버에 연결한다: 접속 시 미리 읽고, 나가면 버린다. */
public final class LivingStatusFeed implements Listener {
    static final String PREFIX = "status_";
    static final String OWNED = "owned_";
    private static final long WARN_MILLIS = 60_000;

    /** 승급 버튼의 조건 목록, § 색 코드 (DeluxeMenus lore). */
    private static final String PROMO = "_promo";
    /** 같은 목록, MiniMessage 문자열 (Glyphwork 툴팁은 § 코드를 거부한다, QA S3B 2026-12-21). */
    private static final String PROMO_MINI = "_promo_mini";
    /** 라이센스 수첩 승급 값 (LICENSE-REQ-032): {@code <id>_promote}, {@code <id>_promote_state}, {@code <id>_promote_xp} 등. */
    private static final String PROMOTE = "_promote";
    /** 가방에 있는 도축 입장권 수 (구매자 무관, POL-069) (`%shktown_status_skinning_tickets%`). */
    private static final String TICKETS = "skinning_tickets";
    /** 표시용 추가 도전권 수: 예전 DB 잔액 + 가방의 도전권 아이템 (`%shktown_status_skinning_passes%`, SLTITEM-REQ-008). */
    private static final String PASSES = "skinning_passes";
    /** 도축장 입장 화면 (`%shktown_status_skinning_enter_<동물>_state%`, `_cost`). */
    private static final String ENTER = "skinning_enter_";

    private final JavaPlugin plugin;
    private static final java.util.regex.Pattern DELIVERY_AMOUNT = java.util.regex.Pattern.compile("(.+)_delivery_(.+)_(need|have)");
    private static final java.util.regex.Pattern EXCHANGE_AMOUNT = java.util.regex.Pattern.compile("(.+)_exchange_(.+)_(need|have)");

    private final LivingStatus status;
    private final StatusCache cache;
    private final PromotionChecklist checklist;
    private final PromotionChecklist miniChecklist;
    private final MainThreadText promotions;
    /** 도축장 입장 화면 값. 도축 모듈은 아이템 로드 뒤에 생기므로 읽을 때 가져온다 (없으면 null). */
    private volatile java.util.function.Supplier<SlaughterModule> slaughter = () -> null;

    private LivingStatusFeed(JavaPlugin plugin, LivingStatus status, StatusCache cache, Messages messages) {
        this.plugin = plugin;
        this.status = status;
        this.cache = cache;
        var server = plugin.getServer();
        this.promotions = new MainThreadText(server::isPrimaryThread,
                task -> server.getScheduler().runTask(plugin, task), System::currentTimeMillis);
        // 메뉴 lore는 § 색 코드 문자열을 받는다.
        this.checklist = new PromotionChecklist((key, pairs) ->
                LegacyComponentSerializer.legacySection().serialize(messages.get(key, pairs)));
        this.miniChecklist = new PromotionChecklist((key, pairs) ->
                MiniMessage.miniMessage().serialize(messages.get(key, pairs)));
    }

    /** 메인 스레드에서 한 번 부른다. */
    public static LivingStatusFeed start(JavaPlugin plugin, DataSource source, LivingStatus status, ServiceGate gate,
                                         Messages messages) {
        var server = plugin.getServer();
        var warned = new java.util.concurrent.atomic.AtomicLong();
        var cache = new StatusCache(id -> {
            try (var connection = source.getConnection()) {
                return status.read(connection, id, java.time.Instant.now());
            }
        }, task -> {
            // 종료 중에는 새로 읽지 않는다.
            if (!plugin.isEnabled() || !gate.accepting()) {
                throw new java.util.concurrent.RejectedExecutionException("종료 중");
            }
            server.getScheduler().runTaskAsynchronously(plugin, task);
        }, System::currentTimeMillis, error -> {
            long now = System.currentTimeMillis();
            long last = warned.get();
            if (!(error instanceof java.util.concurrent.RejectedExecutionException)
                    && now - last >= WARN_MILLIS && warned.compareAndSet(last, now)) {
                plugin.getLogger().log(Level.WARNING, "메뉴 상태를 읽지 못했습니다.", error);
            }
        });
        var feed = new LivingStatusFeed(plugin, status, cache, messages);
        server.getPluginManager().registerEvents(feed, plugin);
        server.getOnlinePlayers().forEach(player -> cache.join(player.getUniqueId()));
        return feed;
    }

    /** 값이 바뀌면 열린 화면을 다시 그린다 (메인 스레드에서 부른다). */
    public void onChange(java.util.function.Consumer<org.bukkit.entity.Player> redraw) {
        cache.onChange(id -> {
            if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    var player = plugin.getServer().getPlayer(id);
                    if (player != null) {
                        redraw.accept(player);
                    }
                });
            }
        });
    }

    /** 도축장 입장 화면 값 {@code skinning_enter_<동물>_state|cost}를 켠다. */
    public void slaughter(java.util.function.Supplier<SlaughterModule> slaughter) {
        this.slaughter = java.util.Objects.requireNonNull(slaughter);
    }

    String text(UUID player, String key) {
        if (key.startsWith(ENTER) && (key.endsWith("_state") || key.endsWith("_cost"))) {
            return promotions.text(player, key, () -> entry(player, key));
        }
        if (key.endsWith(PROMO)) {
            return promotions.text(player, key,
                    () -> promotion(player, key.substring(0, key.length() - PROMO.length()), checklist));
        }
        if (key.endsWith(PROMO_MINI)) {
            return promotions.text(player, key,
                    () -> promotion(player, key.substring(0, key.length() - PROMO_MINI.length()), miniChecklist));
        }
        var next = OfferValues.NEXT.matcher(key);
        if (next.matches()) {
            return promotions.text(player, key, () -> next(player, next.group(1), next.group(2)));
        }
        var license = OfferValues.LICENSE.matcher(key);
        if (license.matches()) {
            var job = status.job(license.group(1));
            return job == null ? StatusCache.UNKNOWN : OfferValues.license(license.group(2), job.offer());
        }
        int promote = key.indexOf(PROMOTE);
        if (promote > 0) {
            return promotions.text(player, key, () -> notebook(player, key.substring(0, promote), key.substring(promote + 1)));
        }
        var amounts = DELIVERY_AMOUNT.matcher(key);
        if (amounts.matches()) {
            return promotions.text(player, key, () -> deliveryAmount(player, amounts.group(1), amounts.group(2), amounts.group(3)));
        }
        var ready = OfferValues.READY.matcher(key);
        if (ready.matches()) {
            return promotions.text(player, key, () -> ready(player, ready.group(1), ready.group(2), ready.group(3)));
        }
        var exchange = EXCHANGE_AMOUNT.matcher(key);
        if (exchange.matches()) {
            return promotions.text(player, key, () -> {
                var job = status.job(exchange.group(1));
                return amount(player, job == null ? null : job.exchanges().get(exchange.group(2)), exchange.group(3));
            });
        }
        if (key.equals(TICKETS)) {
            // 보유 입장권은 DB가 아니라 가방의 아이템이다 (2026-12-16부터 구매자와 무관하게 모두 센다, POL-069)
            return promotions.text(player, key, () -> {
                var online = plugin.getServer().getPlayer(player);
                return online == null ? StatusCache.UNKNOWN : String.valueOf(SlaughterTickets.owned(online));
            });
        }
        if (key.equals(PASSES)) {
            // 캐시는 예전 DB 잔액만 안다. 가방의 도전권 아이템은 메인 스레드에서 지금 값으로 더한다.
            return promotions.text(player, key, () -> passes(player));
        }
        // 거래 진행 중: 원시 상태는 pending, 안내 문구는 "처리 중" (그 밖의 값은 거래 전 값 유지)
        if (cache.busy(player)) {
            if (key.endsWith(LivingStatus.STATE)) {
                return LivingStatus.PENDING;
            }
            if (key.endsWith(LivingStatus.ACTION)) {
                return status.pendingAction();
            }
        }
        return cache.text(player, key);
    }

    /** 가방에 있는 아이템 수 ({@code %shktown_owned_<아이템 ID>%}). 구매·승급이 재료를 거두는 칸과 같은 칸을 센다. */
    String owned(UUID id, String item) {
        return promotions.text(id, OWNED + item, () -> {
            var player = plugin.getServer().getPlayer(id);
            return player == null ? StatusCache.UNKNOWN : String.valueOf(CustomItems.count(player, OfferValues.itemId(item)));
        });
    }

    /** 납품에 필요한 수({@code need})와 지금 가진 수({@code have}). 품목이 여럿이면 모두 더한다 (메인 스레드에서 실행). */
    private String deliveryAmount(UUID id, String license, String quest, String field) {
        var job = status.job(license);
        return amount(id, job == null || job.delivery().isEmpty() ? null : job.delivery().get().quests().get(quest), field);
    }

    /** 거래에 필요한 수({@code need})나 지금 가진 수({@code have}). */
    private String amount(UUID id, kr.shkworld.shktown.config.living.LivingJobOffers.Trade trade, String field) {
        var player = plugin.getServer().getPlayer(id);
        if (trade == null || player == null) {
            return StatusCache.UNKNOWN;
        }
        return String.valueOf(trade.materials().entrySet().stream()
                .mapToInt(material -> field.equals("need") ? material.getValue() : CustomItems.count(player, material.getKey())).sum());
    }

    /**
     * 납품·교환·라이센스 구매 단추를 켤지 ({@link OfferValues#READY}). 명령과 같은 조건을 본다. 명령은 누를 때 다시 확인한다.
     * 메인 스레드에서 실행.
     */
    private String ready(UUID id, String license, String kind, String name) {
        var job = status.job(license);
        var player = plugin.getServer().getPlayer(id);
        if (job == null || player == null) {
            return OfferValues.NONE;
        }
        if (cache.busy(id)) {
            return LivingStatus.PENDING;
        }
        if (kind.equals("license")) {
            var state = cache.text(id, license + "_license" + LivingStatus.STATE);
            return state.equals(StatusCache.LOADING) ? state : OfferValues.licenseReady(job.offer(), state.equals(LivingStatus.OWNED),
                    cache.text(id, license + "_license_history").equals("yes"), balance(player), item -> CustomItems.count(player, item));
        }
        var trade = !kind.equals("delivery") ? job.exchanges().get(name)
                : job.delivery().map(delivery -> delivery.quests().get(name)).orElse(null);
        if (trade == null) {
            return OfferValues.NONE;
        }
        if (kind.equals("delivery")) {
            var state = cache.text(id, license + "_delivery_" + name + LivingStatus.STATE);
            if (!state.equals(LivingStatus.OPEN)) {
                return state;
            }
        }
        return CustomItems.has(player, trade.materials()) ? PromotionChecklist.READY : PromotionChecklist.SHORT;
    }

    /** 표시용 추가 도전권 수 (메인 스레드에서 실행). 캐시 값이 아직 없거나 알 수 없으면 그대로 돌려준다. */
    private String passes(UUID id) {
        var legacy = cache.text(id, PASSES);
        var player = plugin.getServer().getPlayer(id);
        if (legacy.equals(StatusCache.LOADING) || legacy.equals(StatusCache.UNKNOWN) || player == null) {
            return legacy;
        }
        return String.valueOf(SlaughterEntryPlan.displayedPasses(parse(legacy), SlaughterExtraTickets.owned(player)));
    }

    /** 도축장 입장 화면 값 (메인 스레드에서 실행). 라이센스·남은 입장·도전권은 캐시에서, 입장권·우리는 지금 상태로. */
    private String entry(UUID id, String key) {
        var module = slaughter.get();
        if (module == null) {
            return StatusCache.UNKNOWN;
        }
        boolean cost = key.endsWith("_cost");
        var animal = key.substring(ENTER.length(), key.length() - (cost ? "_cost" : "_state").length());
        if (cost) {
            int tickets = module.entryCost(animal);
            return tickets < 0 ? StatusCache.UNKNOWN : String.valueOf(tickets);
        }
        var player = plugin.getServer().getPlayer(id);
        if (player != null && module.inSession(id) && module.entryCost(animal) >= 0) {
            return SlaughterModule.ENTRY_IN_SESSION; // 캐시와 상관없는 값이라 읽는 중에도 바로 보인다 (나가기 단추)
        }
        var grade = cache.text(id, "skinning_grade_raw");
        var left = cache.text(id, "skinning_entries_left");
        var passes = cache.text(id, PASSES); // 예전 DB 잔액만. 가방의 도전권은 entryState가 직접 센다
        if (player == null || grade.equals(StatusCache.LOADING) || left.equals(StatusCache.LOADING)) {
            return StatusCache.LOADING;
        }
        var state = module.entryState(player, animal, !grade.equals(StatusCache.UNKNOWN), parse(left), parse(passes));
        return state == null ? StatusCache.UNKNOWN : state;
    }

    private static int parse(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 승급 버튼의 조건 목록. 경험치·등급은 캐시에서, 잔액·재료는 지금 인벤토리에서 읽는다 (메인 스레드에서 실행). */
    private String promotion(UUID id, String license, PromotionChecklist checklist) {
        var job = status.job(license);
        if (job == null || job.rules().isEmpty()) {
            return StatusCache.UNKNOWN;
        }
        var grade = cache.text(id, license + "_grade_raw");
        var player = plugin.getServer().getPlayer(id);
        if (player == null || grade.equals(StatusCache.LOADING)) {
            return StatusCache.LOADING;
        }
        if (grade.equals(StatusCache.UNKNOWN)) {
            return checklist.noLicense();
        }
        int current = Integer.parseInt(grade);
        var label = job.gradeLabel();
        return checklist.render(label.apply(current), current > 1 ? label.apply(current - 1) : "",
                evaluate(player, job, current, license));
    }

    /** 라이센스 수첩 값 하나 (LICENSE-REQ-032). 메인 스레드에서 실행. */
    private String notebook(UUID id, String license, String field) {
        return judged(id, license, (evaluation, grade) -> checklist.notebook(field, evaluation));
    }

    /** 다음 승급의 원시 값 하나 ({@link OfferValues}). 메인 스레드에서 실행. */
    private String next(UUID id, String license, String field) {
        return judged(id, license, (evaluation, grade) -> OfferValues.next(field, evaluation, grade));
    }

    /** @param value 승급 판정(미보유면 null)과 다음 등급 이름을 받는다 */
    private String judged(UUID id, String license,
                          java.util.function.BiFunction<PromotionChecklist.Evaluation, String, String> value) {
        var job = status.job(license);
        if (job == null || job.rules().isEmpty()) {
            return StatusCache.UNKNOWN;
        }
        var grade = cache.text(id, license + "_grade_raw");
        var player = plugin.getServer().getPlayer(id);
        if (player == null || grade.equals(StatusCache.LOADING)) {
            return StatusCache.LOADING;
        }
        String text;
        if (grade.equals(StatusCache.UNKNOWN)) {
            text = value.apply(null, "");
        } else {
            int current = Integer.parseInt(grade);
            text = value.apply(evaluate(player, job, current, license), current > 1 ? job.gradeLabel().apply(current - 1) : "");
        }
        return text == null ? StatusCache.UNKNOWN : text;
    }

    private PromotionChecklist.Evaluation evaluate(org.bukkit.entity.Player player, LivingStatus.Job job, int grade,
                                                   String license) {
        int xp = Integer.parseInt(cache.text(player.getUniqueId(), license + "_xp_raw"));
        return PromotionChecklist.evaluate(xp, job.rules().get(grade), balance(player),
                material -> CustomItems.count(player, material), LivingStatusFeed::itemName);
    }

    /** @return 알 수 없으면 null */
    private Double balance(org.bukkit.entity.Player player) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return registration == null ? null : registration.getProvider().getBalance(player);
    }

    private static String itemName(String id) {
        try {
            return PlainTextComponentSerializer.plainText().serialize(CustomItems.create(id, 1).effectiveName());
        } catch (IllegalStateException error) {
            return id;
        }
    }

    /** 라이센스 지급·구매·승급 직후 메뉴가 옛 등급을 보여 주지 않도록 바로 다시 읽는다 (CORE-08). */
    @EventHandler
    public void onGradeChanged(kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent event) {
        cache.invalidate(event.player());
    }

    /** 납품·입장권 구매 같은 거래의 시작·끝 (D2): 끝나면 바로 다시 읽어 메뉴가 이전 상태를 보여 주지 않게 한다. */
    @EventHandler
    public void onStatus(kr.shkworld.shktown.listener.living.PlayerStatusEvent event) {
        if (event.phase() == kr.shkworld.shktown.listener.living.PlayerStatusEvent.Phase.BEGIN) {
            cache.begin(event.player());
        } else {
            cache.end(event.player());
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        cache.join(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cache.quit(event.getPlayer().getUniqueId());
        promotions.forget(event.getPlayer().getUniqueId());
    }
}
