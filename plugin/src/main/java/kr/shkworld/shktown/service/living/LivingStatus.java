package kr.shkworld.shktown.service.living;

import java.sql.Connection;
import java.sql.SQLException;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.living.LivingDeliveryStorage;
import kr.shkworld.shktown.persistence.living.SlaughterStorage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * 메뉴용 상태 값 (`%shktown_status_<키>%`). 키는 라이센스 ID로 시작한다:
 * {@code <id>_owned}, {@code <id>_grade}, {@code <id>_xp}, {@code <id>_delivery_<퀘스트>},
 * {@code skinning_entries}, {@code skinning_passes}. {@code <id>_promo}(승급 조건 목록)는 {@link LivingStatusFeed}가 만든다.
 * DB를 읽기만 한다. 기존 Skript 벌목 기록은 여기서 옮기지 않는다 (명령을 처음 쓸 때 옮겨진다).
 */
public final class LivingStatus {
    private record Daily(int limit, ZoneId zone) {}

    private final LivingDeliveryStorage deliveries;
    private final SlaughterStorage slaughter = new SlaughterStorage();
    private final BiFunction<String, Object[], String> text;
    private final Map<LicenseType, LivingJobOffers> jobs = new ConcurrentHashMap<>();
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
        jobs.put(license, offers);
    }

    /** 켜진 직업의 승급 규칙. 꺼졌거나 모르는 라이센스 ID면 null. */
    Map<Integer, LivingJobOffers.Promotion> promotions(String licenseId) {
        for (var job : jobs.entrySet()) {
            if (job.getKey().getId().equals(licenseId)) {
                return job.getValue().promotions();
            }
        }
        return null;
    }

    /** 도축장 일일 입장 제한 (도축이 켜질 때만). */
    public void registerEntries(int limit, ZoneId zone) {
        entries = new Daily(limit, zone);
    }

    /** @param today 시간대별 오늘 날짜 */
    Map<String, String> read(Connection connection, UUID player, Function<ZoneId, LocalDate> today) throws SQLException {
        var values = new HashMap<String, String>();
        for (var job : jobs.entrySet()) {
            readJob(connection, player, job.getKey(), job.getValue(), today, values);
        }
        var daily = entries;
        if (daily != null) {
            var wallet = slaughter.wallet(connection, player, today.apply(daily.zone()).toEpochDay());
            var key = LicenseType.SKINNING.getId();
            values.put(key + "_entries", wallet.entriesToday() + " / " + daily.limit());
            values.put(key + "_passes", String.valueOf(wallet.passes()));
        }
        return values;
    }

    private void readJob(Connection connection, UUID player, LicenseType license, LivingJobOffers offers,
                         Function<ZoneId, LocalDate> today, Map<String, String> values) throws SQLException {
        var key = license.getId();
        var progress = deliveries.licenses().findProgress(connection, player, license);
        values.put(key + "_owned", plain(progress.isPresent() ? "living.status.owned" : "living.status.not-owned"));
        if (progress.isEmpty()) {
            values.put(key + "_grade", StatusCache.UNKNOWN);
            values.put(key + "_xp", StatusCache.UNKNOWN);
        } else {
            int grade = progress.get().grade();
            int xp = progress.get().experience();
            var next = offers.promotions().get(grade);
            values.put(key + "_grade", plain("living.status.grade", "grade", grade));
            values.put(key + "_grade_raw", String.valueOf(grade));
            values.put(key + "_xp_raw", String.valueOf(xp));
            values.put(key + "_xp", next == null ? plain("living.xp.max")
                    : plain("living.xp.detail", "xp", number(xp), "need", number(next.xp())));
        }
        var delivery = offers.delivery();
        if (delivery.isPresent()) {
            long day = today.apply(delivery.get().zone()).toEpochDay();
            for (var quest : delivery.get().quests().keySet()) {
                boolean done = deliveries.doneToday(connection, player, license, quest, day);
                values.put(key + "_delivery_" + quest,
                        plain(done ? "living.status.delivery-done" : "living.status.delivery-open"));
            }
        }
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private String plain(String key, Object... pairs) {
        return text.apply(key, pairs);
    }
}
