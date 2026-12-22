package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Optional;

/**
 * 버스 노선: 정류장(지점 ID, 소문자)을 지나는 순서대로 (TRANSIT-REQ-050~053·061·062). 정류장은 2개 이상이다.
 *
 * @param number      노선 번호 표시 (예: 01). 비어 있을 수 있다
 * @param island      노선이 있는 섬. 정류장은 이 섬에 속한다 (월드 이름과 상관없다, REQ-067)
 * @param fare        이 노선만의 요금. 비어 있으면 bus.fare
 * @param moveSeconds 정류장 사이 이동 시간 (시간표로 도는 노선만)
 * @param stopSeconds 정류장에 서 있는 시간. 이때만 타고 내린다 (시간표로 도는 노선만)
 * @param cabin       승객이 타고 있을 객실. 비어 있으면 버스는 돌지만 탈 수 없다
 * @param item        이 노선 버스로 보여 줄 아이템. 비어 있으면 {@code objects.bus.item}
 */
public record BusRoute(String id, String number, String name, String island, Mode mode, List<String> stops,
                       Optional<Long> fare, int moveSeconds, int stopSeconds, Optional<Cabin> cabin,
                       Optional<String> item) {
    public static final int DEFAULT_MOVE_SECONDS = 3;
    public static final int DEFAULT_STOP_SECONDS = 2;

    /** 운행 방식. 설정의 {@code mode} 값은 소문자 이름이다. */
    public enum Mode {
        /** 마지막 정류장 다음에 첫 정류장으로 돌아오는 순환. */
        LOOP,
        /** 끝에서 온 길을 되돌아가는 왕복. */
        SHUTTLE,
        /** 버스가 돌지 않고, 정류장에서 고른 다른 정류장으로 바로 이동한다 (2섬 임시 방식). */
        TELEPORT
    }

    /**
     * 객실.
     *
     * @param spot   타면 서 있을 자리
     * @param radius 이만큼(블록) 멀어지면 버스에서 벗어난 것으로 본다
     * @param bells  우클릭하면 하차벨이 되는 블록. 비어 있으면 웅크리기가 하차벨이다
     * @param maps   우클릭하면 노선도가 열리는 블록
     */
    public record Cabin(Station spot, double radius, List<Station> bells, List<Station> maps) {
        public Cabin {
            bells = List.copyOf(bells);
            maps = List.copyOf(maps);
        }
    }

    public BusRoute {
        stops = List.copyOf(stops);
    }

    public boolean serves(String stationId) {
        return stops.contains(stationId);
    }

    /** 시간표대로 도는 노선인가. */
    public boolean scheduled() {
        return mode != Mode.TELEPORT;
    }

    /** 화면에 보이는 노선 이름: 번호가 있으면 앞에 붙인다. */
    public String label() {
        return number.isEmpty() ? name : number + " " + name;
    }
}
