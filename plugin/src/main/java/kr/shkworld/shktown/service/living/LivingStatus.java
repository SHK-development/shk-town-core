package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.config.time.TimeSettings;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.IntFunction;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.ProfessionalGrade;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;
import kr.shkworld.shktown.persistence.living.SlaughterStorage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * 메뉴용 상태 값 (`%shktown_status_<키>%`). 키는 라이센스 ID로 시작한다:
 * {@code <id>_owned}, {@code <id>_grade}, {@code <id>_xp}, {@code <id>_xp_now}(지금 경험치만), {@code <id>_delivery_<퀘스트>},
 * {@code skinning_entries}, {@code skinning_entries_left}, {@code skinning_passes}. {@code <id>_promo}(승급 조건 목록)와 {@code <id>_promote*}(라이센스 수첩,
 * LICENSE-REQ-032), 그림 목록에 쓰는 {@code <id>_license_*}·{@code <id>_next_*}({@link OfferValues})는 {@link LivingStatusFeed}가 만든다.
 * {@code <id>_license_history}는 구매에 필요한 이력이 있으면 yes, 없으면 no다. 전문 직업(켜진 7개 모두)도 {@link #registerProfession}으로 같은 키를 채운다.
 * DB를 읽기만 한다. 기존 Skript 벌목 기록은 여기서 옮기지 않는다 (명령을 처음 쓸 때 옮겨진다).
 */
public final class LivingStatus {
    /** 원시 상태 키 접미사: 값은 {@link #OPEN}·{@link #DONE}, 거래 진행 중이면 {@link #PENDING} (DM 요구 조건용, 번역하지 않는다). */
    static final String STATE = "_state";
    /** 버튼 안내 문구 키 접미사 (messages.yml). */
    static final String ACTION = "_action";
    static final String OPEN = "open";
    static final String DONE = "done";
    static final String PENDING = "pending";

    /** 기본 입장권 오늘 구매 한도에 닿음 ({@link #STATE} 값). */
    static final String LIMIT = "limit";
    /** 라이센스 보유 ({@link #STATE} 값). 미보유는 {@link #OPEN}(구매 가능). */
    static final String OWNED = "owned";

    private record Daily(int limit, int basicDaily, ZoneId zone) {}

    /**
     * 승급 규칙 하나 (생활·전문 공통): 지금 등급에서 다음 등급으로 가는 경험치·비용·재료.
     * available이 false면 아직 열리지 않은 승급이다 (수첩 "준비 중", THEFT-OPEN-001).
     */
    public record Rule(int xp, long price, Map<String, Integer> materials, boolean available) {
        public Rule(int xp, long price, Map<String, Integer> materials) {
            this(xp, price, materials, true);
        }
    }

    /** 라이센스를 살 때 드는 돈과 재료. */
    public record Offer(long price, Map<String, Integer> materials) {}

    /** 보유한 라이센스의 등급 번호(작을수록 높음)와 경험치. */
    public record Progress(int grade, int xp) {}

    /** 라이센스 진행도 읽기. 미보유(전문 라이센스를 내려놓은 경우 포함)면 비어 있다. */
    @FunctionalInterface
    public interface ProgressReader {
        Optional<Progress> read(Connection connection, UUID player) throws SQLException;
    }

    /**
     * @param rules   지금 등급 번호 → 승급 규칙 (최고 등급은 없음)
     * @param offer   라이센스 구매 조건. 팔지 않으면 null
     * @param history 라이센스를 살 이력이나 선행 라이센스가 있는가
     */
    record Job(Map<Integer, Rule> rules, Offer offer, HistoryReader history, Optional<LivingJobOffers.Delivery> delivery,
               Map<String, LivingJobOffers.Trade> exchanges, ProgressReader progress,
               IntFunction<String> gradeLabel) {}

    /** 다른 라이센스를 땄던 이력이 있어야 사는 라이센스(재활용)의 조건 읽기. */
    @FunctionalInterface
    public interface HistoryReader {
        HistoryReader NOT_NEEDED = (connection, player) -> true;

        boolean met(Connection connection, UUID player) throws SQLException;
    }

    private final LivingDeliveryStorage deliveries;
    private final SlaughterStorage slaughter = new SlaughterStorage();
    private final BiFunction<String, Object[], String> text;
    private final Map<LicenseType, Job> jobs = new ConcurrentHashMap<>();
    private volatile Daily entries;

    public LivingStatus(LivingDeliveryStorage deliveries, Messages messages) {
        this(deliveries, (key, pairs) -> PlainTextComponentSerializer.plainText().serialize(messages.get(key, pairs)));
    }

    /** @param text 문구 키와 자리표시자 쌍을 글자로 바꾼다 */
    LivingStatus(LivingDeliveryStorage deliveries, BiFunction<String, Object[], String> text) {
        this.deliveries = deliveries;
        this.text = text;
    }

    /** 설정 검증이 끝난 직업만 등록한다. */
    public void register(LicenseType license, LivingJobOffers offers) {
        var rules = new HashMap<Integer, Rule>();
        offers.promotions().forEach((grade, rule) -> rules.put(grade, new Rule(rule.xp(), rule.price(), rule.materials())));
        var offer = offers.purchase().map(purchase -> new Offer(purchase.price(), purchase.materials())).orElse(null);
        jobs.put(license, new Job(Map.copyOf(rules), offer, (connection, player) -> requirementsMet(connection, player, offers),
                offers.delivery(), offers.exchanges(),
                (connection, player) -> deliveries.licenses().findProgress(connection, player, license)
                        .map(progress -> new Progress(progress.grade(), progress.experience())),
                grade -> plain("living.status.grade", "grade", grade)));
    }

    /** 전문 직업 (라이센스 수첩, LICENSE-REQ-032). 등급 이름은 3급·준2급처럼 {@link ProfessionalGrade}를 따른다. 납품은 없다. */
    public void registerProfession(LicenseType license, Map<Integer, Rule> rules, Offer offer, HistoryReader history,
                                   ProgressReader progress) {
        jobs.put(license, new Job(Map.copyOf(rules), offer, history, Optional.empty(), Map.of(), progress,
                grade -> ProfessionalGrade.ofNumber(grade).label()));
    }

    /** 라이센스를 사는 데 필요한 선행 라이센스를 모두 가졌는가. */
    private boolean requirementsMet(Connection connection, UUID player, LivingJobOffers offers) throws SQLException {
        if (offers.purchase().isEmpty()) {
            return true;
        }
        for (var required : offers.purchase().get().requires().entrySet()) {
            var progress = deliveries.licenses().findProgress(connection, player, required.getKey());
            if (progress.isEmpty() || progress.get().grade() > required.getValue()) {
                return false;
            }
        }
        return true;
    }

    /** 켜진 직업. 꺼졌거나 모르는 라이센스 ID면 null. */
    Job job(String licenseId) {
        for (var job : jobs.entrySet()) {
            if (job.getKey().getId().equals(licenseId)) {
                return job.getValue();
            }
        }
        return null;
    }

    /** 도축장 일일 입장 제한과 기본 입장권 하루 구매 한도 (도축이 켜질 때만). */
    public void registerEntries(int limit, int basicDaily, ZoneId zone) {
        entries = new Daily(limit, basicDaily, zone);
    }

    /** @param now 이 값을 만드는 시각 (시간대별 날짜·일일 납품 기간 번호를 여기서 정한다) */
    Map<String, String> read(Connection connection, UUID player, Instant now) throws SQLException {
        var values = new HashMap<String, String>();
        for (var job : jobs.entrySet()) {
            readJob(connection, player, job.getKey(), job.getValue(), now, values);
        }
        var daily = entries;
        if (daily != null) {
            var wallet = slaughter.wallet(connection, player, TimeSettings.slaughterPeriod(now, daily.zone()));
            var reset = TimeSettings.slaughter().resetText(now, daily.zone());
            var key = LicenseType.SKINNING.getId();
            values.put(key + "_reset", reset);
            values.put(key + "_period", TimeSettings.slaughter().lengthText());
            values.put(key + "_entries", wallet.entriesToday() + " / " + daily.limit());
            // 예전 DB 잔액만이다. 표시 값은 LivingStatusFeed가 가방의 추가 도전권 아이템을 더해 만든다.
            values.put(key + "_passes", String.valueOf(wallet.passes()));
            // 입장 화면(입장 전용 NPC)용 원시 값: 오늘 남은 기본 입장 횟수. 다 쓰면 예전 도전권 잔액, 그다음 가방의 추가 도전권 아이템이 쓰인다.
            values.put(key + "_entries_left", String.valueOf(Math.max(0, daily.limit() - wallet.entriesToday())));
            // 기본 입장권: 오늘 구매 수와 한도, 구매 가능 여부 (D5). 추가 입장권은 한도가 없다.
            boolean full = wallet.basicBoughtToday() >= daily.basicDaily();
            values.put(key + "_basic_bought", wallet.basicBoughtToday() + " / " + daily.basicDaily());
            values.put(key + "_basic" + STATE, full ? LIMIT : OPEN);
            values.put(key + "_basic" + ACTION, full ? plain("living.status.ticket-action-limit", "limit", daily.basicDaily(),
                    "period", TimeSettings.slaughter().lengthText(), "reset", reset)
                    : plain("living.status.buy-action-open"));
        }
        return values;
    }

    private void readJob(Connection connection, UUID player, LicenseType license, Job job,
                         Instant now, Map<String, String> values) throws SQLException {
        var key = license.getId();
        var progress = job.progress().read(connection, player);
        values.put(key + "_owned", plain(progress.isPresent() ? "living.status.owned" : "living.status.not-owned"));
        // 라이센스 구매 버튼 (D2·D5): 이미 보유하면 다시 살 수 있는 것처럼 보이지 않게
        values.put(key + "_license" + STATE, progress.isPresent() ? OWNED : OPEN);
        values.put(key + "_license" + ACTION, plain(progress.isPresent() ? "living.status.license-action-owned"
                : "living.status.buy-action-open"));
        values.put(key + "_license_history", job.history().met(connection, player) ? "yes" : "no");
        if (progress.isEmpty()) {
            values.put(key + "_grade", StatusCache.UNKNOWN);
            values.put(key + "_xp", StatusCache.UNKNOWN);
        } else {
            int grade = progress.get().grade();
            int xp = progress.get().xp();
            var next = job.rules().get(grade);
            values.put(key + "_grade", job.gradeLabel().apply(grade));
            values.put(key + "_grade_raw", String.valueOf(grade));
            values.put(key + "_xp_raw", String.valueOf(xp));
            values.put(key + "_xp_now", number(xp));
            values.put(key + "_xp_next_raw", next == null ? "" : String.valueOf(next.xp()));
            values.put(key + "_xp", next == null ? plain("living.xp.max")
                    : plain("living.xp.detail", "xp", number(xp), "need", number(next.xp())));
        }
        var delivery = job.delivery();
        if (delivery.isPresent()) {
            long day = TimeSettings.dailyQuestPeriod(now, delivery.get().zone());
            for (var quest : delivery.get().quests().keySet()) {
                boolean done = deliveries.doneToday(connection, player, license, quest, day);
                var base = key + "_delivery_" + quest;
                values.put(base, plain(done ? "living.status.delivery-done" : "living.status.delivery-open"));
                // 메뉴 조건(클릭 가능 여부)용 원시 값과, 버튼 안내 문구 (D2: 완료한 납품이 다시 가능해 보이지 않게)
                values.put(base + STATE, done ? DONE : OPEN);
                var reset = TimeSettings.dailyQuest().resetText(now, delivery.get().zone());
                values.put(base + "_reset", reset);
                values.put(base + ACTION, done ? plain("living.status.delivery-action-done", "reset", reset)
                        : plain("living.status.delivery-action-open"));
            }
        }
    }

    /** 거래 진행 중 버튼 안내 문구. */
    String pendingAction() {
        return plain("living.status.action-pending");
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private String plain(String key, Object... pairs) {
        return text.apply(key, pairs);
    }
}
