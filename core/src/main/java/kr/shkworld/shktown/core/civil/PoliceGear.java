package kr.shkworld.shktown.core.civil;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;

/**
 * 경찰 장비 구매 규칙 (CIVIL-REQ-023). Bukkit과 돈에 의존하지 않는다. {@code civil-service.yml}의 {@code police.gear}를
 * 읽고({@link #parse}), 구매 가능 여부({@link #check})와 메뉴 값({@link #placeholder})을 정한다.
 *
 * <p>경찰청장(경찰청 기관장)만 사고, 값은 경찰 공금에서 나간다. 공금이 모자라도 산다(적자가 될 수 있다). 가격이 없는 장비는
 * 구매 불가(경찰 진압 방패)다. 지급할 CraftEngine 아이템이 아직 없는 장비는 가격은 보이되 사지 못한다(장비 기획서 대기).
 */
public final class PoliceGear {
    private PoliceGear() {}

    /** 장비 ID: 메뉴 단추({@code 경찰장비 구매 <ID>})와 자리표시자 이름에 쓰인다. */
    private static final Pattern ID = Pattern.compile("[a-z0-9_]{1,32}");
    private static final String RAW = "_raw";

    /** 메뉴 값 {@code gear_state}. */
    public enum Viewer {
        /** 경찰청장: 살 수 있다. */
        CHIEF("chief"),
        /** 경찰청 소속: 보기만 한다. */
        MEMBER("member"),
        /** 그 밖. */
        NONE("");

        private final String key;

        Viewer(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }
    }

    /**
     * @param id     장비 ID
     * @param name   안내에 보일 이름
     * @param price  가격(원). 비면 구매 불가
     * @param items  지급할 CraftEngine 아이템 ID. 제복처럼 여러 개가 한 세트일 수 있다. 비면 아직 살 수 없다(준비 중)
     * @param amount 아이템마다 한 번에 주는 수 (탄약 30발 등)
     */
    public record Item(String id, String name, OptionalLong price, List<String> items, int amount) {
        public Item {
            items = List.copyOf(items);
        }

        /** 한 번 사면 받는 개수. */
        public int total() {
            return items.size() * amount;
        }

        public boolean ready() {
            return forSale() && !items.isEmpty();
        }

        public boolean forSale() {
            return price.isPresent();
        }
    }

    public record Config(Map<String, Item> items, int fundRefreshSeconds) {
        public static final int DEFAULT_REFRESH_SECONDS = 30;

        public Config {
            items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
            if (fundRefreshSeconds < 1) {
                throw new IllegalArgumentException("fund-refresh-seconds는 1 이상이어야 합니다.");
            }
        }

        public Optional<Item> item(String id) {
            return id == null ? Optional.empty() : Optional.ofNullable(items.get(id.toLowerCase(Locale.ROOT)));
        }
    }

    /** 구매를 거절한 이유. 모두 공금을 빼기 전에 거절한다. 메시지 키는 이름의 소문자·하이픈. */
    public enum Refusal {
        NOT_CHIEF, UNKNOWN, NOT_FOR_SALE, NOT_READY;

        public String key() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /**
     * {@code police.gear}. 잘못된 장비는 경고를 남기고 뺀다 (나머지는 쓴다).
     *
     * @param node {@code police.gear}의 값 (없으면 빈 맵)
     */
    public static Config parse(Map<String, Object> node, List<String> warnings) {
        var items = new LinkedHashMap<String, Item>();
        if (node.get("items") instanceof Map<?, ?> entries) {
            for (var entry : entries.entrySet()) {
                var id = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
                var problem = item(id, entry.getValue(), items::put);
                if (problem != null) {
                    warnings.add("장비 " + id + ": " + problem + " (이 장비는 쓰지 않습니다)");
                }
            }
        }
        int refresh = Config.DEFAULT_REFRESH_SECONDS;
        var configured = node.get("fund-refresh-seconds");
        if (configured instanceof Number number && number.intValue() >= 1) {
            refresh = number.intValue();
        } else if (configured != null) {
            warnings.add("fund-refresh-seconds는 1 이상 정수여야 합니다: " + configured + " (기본값 " + refresh + "초)");
        }
        return new Config(items, refresh);
    }

    /** @return 문제가 있으면 그 설명, 없으면 null (그리고 {@code put}으로 넣는다) */
    private static String item(String id, Object value, java.util.function.BiConsumer<String, Item> put) {
        if (!ID.matcher(id).matches()) {
            return "ID는 영문 소문자·숫자·_ 32자 이하여야 합니다";
        }
        if (id.endsWith(RAW)) {
            return "ID가 _raw로 끝나면 숫자 값 자리표시자와 겹칩니다";
        }
        if (!(value instanceof Map<?, ?> fields)) {
            return "name·price·item을 가진 항목이어야 합니다";
        }
        var name = fields.get("name") == null ? "" : String.valueOf(fields.get("name")).trim();
        if (name.isEmpty()) {
            return "name이 없습니다";
        }
        var price = OptionalLong.empty();
        var rawPrice = fields.get("price");
        if (rawPrice != null) {
            if (!(rawPrice instanceof Number number) || number.longValue() < 1 || number.doubleValue() != number.longValue()) {
                return "price는 1 이상 정수여야 합니다 (구매 불가면 price를 빼세요)";
            }
            price = OptionalLong.of(number.longValue());
        }
        var items = new java.util.ArrayList<String>();
        var rawItems = fields.get("items") == null ? fields.get("item") : fields.get("items");
        for (var raw : rawItems instanceof List<?> list ? list : java.util.Collections.singletonList(rawItems)) {
            var item = raw == null ? "" : String.valueOf(raw).trim();
            if (!item.isEmpty()) {
                items.add(item);
            }
        }
        int amount = 1;
        var rawAmount = fields.get("amount");
        if (rawAmount != null) {
            if (!(rawAmount instanceof Number number) || number.intValue() < 1 || number.intValue() > 64 * 36) {
                return "amount는 1 이상 정수여야 합니다";
            }
            amount = number.intValue();
        }
        put.accept(id, new Item(id, name, price, items, amount));
        return null;
    }

    /** 살 수 있으면 그 장비, 아니면 거절 이유. 지급 공간·아이템 생성은 호출자가 본다. */
    public static Result check(Config config, String id, Viewer viewer) {
        if (viewer != Viewer.CHIEF) {
            return new Result(null, Refusal.NOT_CHIEF);
        }
        var item = config.item(id).orElse(null);
        if (item == null) {
            return new Result(null, Refusal.UNKNOWN);
        }
        if (!item.forSale()) {
            return new Result(item, Refusal.NOT_FOR_SALE);
        }
        if (!item.ready()) {
            return new Result(item, Refusal.NOT_READY);
        }
        return new Result(item, null);
    }

    /** @param refusal 비면 살 수 있다 */
    public record Result(Item item, Refusal refusal) {
        public boolean ok() {
            return refusal == null;
        }
    }

    /**
     * 메뉴 값. {@code key}는 {@code police_} 뒤 부분이다: {@code gear_state}, {@code fund}, {@code fund_raw},
     * {@code gear_price_<ID>}, {@code gear_price_<ID>_raw}, {@code gear_ready_<ID>}(yes면 지금 살 수 있는 장비, 빈 값이면 구매 불가나
     * 준비 중). 쉼표 서식 값에 "원"은 붙이지 않는다(메뉴가 붙인다).
     * 가격이 없는 장비의 가격은 빈 값(구매 불가)이다. 공금을 아직 읽지 못했으면 공금은 빈 값이다.
     *
     * @return 모르는 키면 null
     */
    public static String placeholder(String key, Config config, Viewer viewer, OptionalLong fund) {
        switch (key) {
            case "gear_state":
                return viewer.key();
            case "fund":
                return fund.isPresent() ? grouped(fund.getAsLong()) : "";
            case "fund_raw":
                return fund.isPresent() ? Long.toString(fund.getAsLong()) : "";
            default:
                break;
        }
        if (key.startsWith("gear_ready_")) {
            var item = config.items().get(key.substring("gear_ready_".length()));
            return item == null ? null : item.ready() ? "yes" : "";
        }
        if (!key.startsWith("gear_price_")) {
            return null;
        }
        var id = key.substring("gear_price_".length());
        boolean raw = false;
        if (!config.items().containsKey(id) && id.endsWith(RAW)) {
            id = id.substring(0, id.length() - RAW.length());
            raw = true;
        }
        var item = config.items().get(id);
        if (item == null) {
            return null;
        }
        if (!item.forSale()) {
            return "";
        }
        long price = item.price().getAsLong();
        return raw ? Long.toString(price) : grouped(price);
    }

    /** 천 단위 쉼표. 적자는 -로 시작한다 (-1,000). */
    public static String grouped(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }
}
