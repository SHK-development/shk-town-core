package kr.shkworld.shktown.core.transit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

/**
 * 휴대폰으로 부르는 택시 (TRANSIT-REQ-087~092). 일반 택시는 승차장 표지판 가까이에서, VIP 택시는 도로 가까이에서 부른다.
 *
 * @param waitSeconds 결제한 뒤 탈 때까지의 호출 대기
 * @param standRadius 표지판에서 이만큼(블록) 안에서 일반 택시를 부르고, 대기 중에도 벗어나지 않아야 한다
 * @param road        VIP 택시를 부를 수 있는 도로
 * @param island      호출 위치의 섬을 근처 지점으로 알 수 없을 때 쓰는 섬
 * @param interIsland 다른 섬으로도 가는가
 * @param categories  목적지로 보여 줄 유형 ({@link TransitMode#key})
 * @param scene       뒷좌석 연출. 있으면 {@link TaxiPlan#cells}가 연출의 칸이고, 없으면 지은 칸이다
 */
public record TaxiRules(TaxiPlan normal, TaxiPlan vip, int waitSeconds, double standRadius, Road road, String island,
                        boolean interIsland, Set<String> categories, Optional<TaxiScene> scene) {
    /**
     * @param blocks 도로로 보는 블록 (CraftEngine 또는 바닐라 ID). 비어 있으면 VIP 택시를 부를 수 없다
     * @param range  옆으로 이만큼(블록) 안에 도로가 있어야 한다
     * @param height 발밑에서 위아래로 살피는 칸 수. 다리 위나 지하도의 도로를 잡지 않게 좁게 둔다
     */
    public record Road(Set<String> blocks, double range, int height) {
        static final Road DEFAULT = new Road(Set.of(), 3, 2);

        public Road {
            blocks = Set.copyOf(blocks);
        }

        /** 옆으로 {@code dx}, {@code dz}만큼 떨어진 칸이 범위 안인가. 선 자리에서 그 칸의 가장 가까운 면까지 잰다. */
        public boolean reaches(double x, double z, int blockX, int blockZ) {
            double dx = Math.max(0, Math.max(blockX - x, x - blockX - 1));
            double dz = Math.max(0, Math.max(blockZ - z, z - blockZ - 1));
            return dx * dx + dz * dz <= range * range;
        }
    }

    static final TaxiRules DEFAULT = new TaxiRules(TaxiPlan.NORMAL,
            new TaxiPlan(vipRates(TaxiRates.NORMAL), 1800, 3, 100, List.of()), 3, 4, Road.DEFAULT, "", false,
            new LinkedHashSet<>(List.of("building", "taxi", "bus")), Optional.empty());

    public TaxiRules {
        categories = Collections.unmodifiableSet(new LinkedHashSet<>(categories));
    }

    /** VIP 요금에 따로 적지 않은 값은 일반 택시를 따른다. */
    static TaxiRates vipRates(TaxiRates normal) {
        return new TaxiRates(TaxiRates.VIP_BASE_FARE, normal.perBlock(), normal.interIslandDistance(),
                normal.crossWorldSurchargePercent(), normal.minFare(), normal.maxFare());
    }

    public TaxiPlan plan(TaxiKind kind) {
        return kind == TaxiKind.VIP ? vip : normal;
    }

    /** 부를 준비가 되었는가: 내부 칸이 등록되었고, VIP는 도로 블록도 정해졌다. */
    public boolean open(TaxiKind kind) {
        return !plan(kind).cells().isEmpty() && (kind == TaxiKind.NORMAL || !road.blocks().isEmpty());
    }

    // --- 출발지 ---

    /** 일반 택시를 부를 수 있는 가장 가까운 승차장. */
    public Optional<Station> stand(TransitNetwork network, String world, double x, double y, double z) {
        return network.stations(TransitMode.TAXI).stream()
                .filter(stand -> stand.world().equals(world) && squared(stand, x, y, z) <= standRadius * standRadius)
                .min(Comparator.comparingDouble(stand -> squared(stand, x, y, z)));
    }

    /** VIP 택시의 출발지: 부른 자리 그대로. 섬은 같은 월드의 가장 가까운 지점을 따른다. */
    public Station spot(TransitNetwork network, String world, double x, double y, double z, float yaw, float pitch) {
        var nearIsland = Arrays.stream(TransitMode.values()).flatMap(mode -> network.stations(mode).stream())
                .filter(station -> station.world().equals(world))
                .min(Comparator.comparingDouble(station -> squared(station, x, y, z))).map(Station::island).orElse(island);
        return new Station("spot@" + (int) Math.floor(x) + "," + (int) Math.floor(z), TransitMode.TAXI, "부른 곳", nearIsland,
                world, x, y, z, yaw, pitch, Optional.empty());
    }

    private static double squared(Station station, double x, double y, double z) {
        double dx = station.x() - x;
        double dy = station.y() - y;
        double dz = station.z() - z;
        return dx * dx + dy * dy + dz * dz;
    }

    // --- 목적지 ---

    /**
     * 갈 수 있는 곳: 건물, 승차장, 버스 정류장, 기차역 순서로 설정에 적은 차례(노선도 번호순)대로. 출발한 승차장은 뺀다.
     * 다른 섬은 설정으로 켰을 때만 넣는다.
     */
    public List<TransitOptions.Option> destinations(TransitNetwork network, TaxiKind kind, Station from) {
        var plan = plan(kind);
        var result = new ArrayList<TransitOptions.Option>();
        for (var mode : List.of(TransitMode.BUILDING, TransitMode.TAXI, TransitMode.BUS, TransitMode.TRAIN)) {
            if (!categories.contains(mode.key())) {
                continue;
            }
            for (var station : network.stations(mode)) {
                boolean sameIsland = station.island().equals(from.island());
                if (station.id().equals(from.id()) || !sameIsland && !interIsland) {
                    continue;
                }
                double distance = TaxiFare.travelled(plan.rates(), network, from, station);
                result.add(new TransitOptions.Option(station,
                        OptionalLong.of(TaxiFare.fare(plan.rates(), network, from, station)),
                        sameIsland ? OptionalDouble.of(distance) : OptionalDouble.empty(),
                        OptionalInt.of(plan.rideSeconds(distance))));
            }
        }
        return result;
    }
}
