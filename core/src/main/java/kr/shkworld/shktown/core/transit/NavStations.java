package kr.shkworld.shktown.core.transit;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import kr.shkworld.shktown.core.navigation.NavDestinations;

/**
 * 택시 목적지로 쓸 내비 목적지 (TRANSIT-DEC-004 임시 결정). navigation.yml의 목적지 중 설정한 분류의 것을 택시 도착 지점으로
 * 바꾼다. 위치는 내비 목적지가 이미 locations.yml에서 풀어 둔 값이며 바라보는 방향은 없다 (0). 개인 상점은 분류(shop)를
 * 목록에서 빼는 것으로 제외한다.
 */
public final class NavStations {
    private NavStations() {
    }

    /** 정류장·역·승강장을 내비 목적지로 쓰기 위한 {@code navigation.yml} 형식의 항목 (TRANSIT-REQ-055). 좌표는 같은 지점을 가리킨다. */
    public static List<Map<String, Object>> entries(TransitNetwork network) {
        return Arrays.stream(TransitMode.values()).flatMap(mode -> network.stations(mode).stream())
                .map(station -> Map.<String, Object>of("id", station.id(), "name", station.name(), "category",
                        station.mode().key(), "ref", station.id()))
                .toList();
    }

    public static List<Station> of(NavDestinations destinations, Set<String> categories) {
        return destinations.all().stream()
                .filter(destination -> categories.contains(destination.category().id()))
                .map(destination -> new Station(destination.id().toLowerCase(Locale.ROOT), TransitMode.TAXI,
                        destination.name(), destination.world(), destination.x(), destination.y(), destination.z(), 0, 0,
                        Optional.<Station.Side>empty()))
                .toList();
    }
}
