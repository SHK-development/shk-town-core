package kr.shkworld.shktown.config.cityhall;

import org.bukkit.configuration.ConfigurationSection;

/**
 * config.yml {@code cityhall.taxi}: 시청 택시권 사용 (CITYHALL-REQ-016). 목적지는 여기 없다: 전입 대기와 같은
 * {@code cityhall.arrival.waiting-location}(좌표 또는 {@code ref: <지점 id>})을 쓴다. 잘못된 값은 IllegalArgumentException으로
 * 거절한다 (택시권만 끄고 서버는 계속 켠다).
 *
 * @param ticketItem     [시청] 택시권 CraftEngine ID (cityhall.shop 택시권 상품과 같은 ID)
 * @param cooldownMillis 한 번 쓴 뒤 다시 쓸 수 있을 때까지의 시간 [임시]
 * @param searchRange    대기구역 지점 둘레에서 안전한 자리를 찾는 반경(블록) [임시]
 */
public record CityHallTaxiSettings(boolean enabled, String ticketItem, long cooldownMillis, int searchRange) {
    public static final String DEFAULT_TICKET_ITEM = "shktown:cityhall_taxi_ticket";
    public static final int DEFAULT_COOLDOWN_SECONDS = 5;
    public static final int DEFAULT_SEARCH_RANGE = 3;

    public CityHallTaxiSettings {
        if (ticketItem == null || ticketItem.isBlank()) {
            throw new IllegalArgumentException("cityhall.taxi.ticket-item이 비어 있습니다");
        }
        if (cooldownMillis < 0) {
            throw new IllegalArgumentException("cityhall.taxi.cooldown-seconds는 0 이상이어야 합니다");
        }
        if (searchRange < 0) {
            throw new IllegalArgumentException("cityhall.taxi.search-range는 0 이상이어야 합니다");
        }
    }

    /** {@code taxi}가 없으면 꺼진 설정. */
    public static CityHallTaxiSettings parse(ConfigurationSection taxi) {
        if (taxi == null) {
            return new CityHallTaxiSettings(false, DEFAULT_TICKET_ITEM, DEFAULT_COOLDOWN_SECONDS * 1000L,
                    DEFAULT_SEARCH_RANGE);
        }
        return new CityHallTaxiSettings(taxi.getBoolean("enabled", false),
                taxi.getString("ticket-item", DEFAULT_TICKET_ITEM),
                taxi.getLong("cooldown-seconds", DEFAULT_COOLDOWN_SECONDS) * 1000L,
                taxi.getInt("search-range", DEFAULT_SEARCH_RANGE));
    }
}
