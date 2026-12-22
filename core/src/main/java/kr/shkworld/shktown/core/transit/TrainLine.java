package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.Optional;
import kr.shkworld.shktown.core.location.Zone;

/**
 * 두 섬을 잇는 기차 (TRANSIT-REQ-093~095). 표를 쓰면 대기 구역으로 가고, 매 {@code intervalSeconds}초에 상대편 역으로 옮긴다.
 *
 * @param ends            운행에 필요한 지점을 모두 등록한 역. 두 곳이어야 운행한다
 * @param cooldownSeconds 도착한 뒤 다시 탈 때까지
 * @param cancelMenu      기다리다 웅크리면 여는 화면
 */
public record TrainLine(Ticket ticket, String cancelMenu, int intervalSeconds, int cooldownSeconds, List<End> ends) {
    static final TrainLine DEFAULT = new TrainLine(new Ticket("shktown:transit_train_ticket", 1000, 8), "shk-train-cancel", 60,
            300, List.of());

    /**
     * 기차표.
     *
     * @param sellerRange 판매원에게서 이만큼(블록) 안에 있어야 살 수 있다
     */
    public record Ticket(String item, long price, double sellerRange) {
    }

    /**
     * 역 하나.
     *
     * @param gates      우클릭하면 타는 블록
     * @param gateZones  안의 어느 블록이든 우클릭하면 타는 구역
     * @param hall       표를 쓴 뒤 기다리는 자리
     * @param area       기다리는 동안 다닐 수 있는 구역. 없으면 {@code hall} 둘레 {@code hallRadius}
     * @param platform   취소하거나 접속을 끊은 사람이 돌아가는 승강장
     * @param arrive     상대편 역에서 온 사람이 내리는 자리. 따로 적지 않으면 승강장
     * @param seller     기차표 판매원
     * @param sign       다음 출발 시각을 띄우는 자리
     */
    public record End(String id, String name, String island, List<Station> gates, List<Zone> gateZones, Station hall,
                      Optional<Zone> area, double hallRadius, Station platform, Station arrive, Optional<Station> seller,
                      Optional<Station> sign) {
        /** 대기 구역 안인가. */
        public boolean waiting(String world, double x, double y, double z) {
            return area.map(zone -> zone.contains(world, floor(x), floor(y), floor(z)))
                    .orElseGet(() -> within(hall, hallRadius, world, x, y, z));
        }

        boolean gate(String world, int x, int y, int z) {
            return gates.stream().anyMatch(gate -> gate.world().equals(world) && floor(gate.x()) == x && floor(gate.y()) == y
                    && floor(gate.z()) == z) || gateZones.stream().anyMatch(zone -> zone.contains(world, x, y, z));
        }
    }

    public TrainLine {
        ends = List.copyOf(ends);
    }

    /** 양쪽 역을 모두 등록해 운행하는가. */
    public boolean open() {
        return ends.size() == 2;
    }

    /** 이 시각에서 다음 기차가 떠날 때까지 남은 초. */
    public int secondsToDeparture(long now) {
        return TrainClock.secondsUntil(new TrainClock(intervalSeconds).nextDeparture(now), now);
    }

    public Optional<End> end(String id) {
        return ends.stream().filter(end -> end.id().equals(id)).findFirst();
    }

    /** 상대편 역. */
    public Optional<End> other(End from) {
        return open() ? ends.stream().filter(end -> !end.id().equals(from.id())).findFirst() : Optional.empty();
    }

    /** 이 블록이 개찰구나 기차인 역. */
    public Optional<End> gateAt(String world, int x, int y, int z) {
        return ends.stream().filter(end -> end.gate(world, x, y, z)).findFirst();
    }

    /** 이 자리에서 이용할 수 있는 판매원의 역. */
    public Optional<End> sellerNear(String world, double x, double y, double z) {
        return ends.stream().filter(end -> end.seller().filter(seller -> within(seller, ticket.sellerRange(), world, x, y, z))
                .isPresent()).findFirst();
    }

    private static boolean within(Station at, double range, String world, double x, double y, double z) {
        double dx = at.x() - x;
        double dy = at.y() - y;
        double dz = at.z() - z;
        return at.world().equals(world) && dx * dx + dy * dy + dz * dz <= range * range;
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }
}
