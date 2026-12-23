package kr.shkworld.shktown.core.transit;

import java.util.List;
import java.util.stream.Stream;

/**
 * 택시 뒷좌석 연출 (transit.yml {@code taxi.scene}). 빈 하늘에 앉힌 승객에게만 차 안과 거리, 하늘 모델을 보여 주고 거리만 뒤로 흘려
 * 달리는 것처럼 보이게 한다. 배치의 기준점은 등록한 지점(차 바닥 가운데의 도로 높이)이고 앞은 그 지점의 yaw다.
 *
 * @param normal     일반 택시의 칸
 * @param vip        VIP 택시의 칸
 * @param preview    운영자의 시험 운행만 쓰는 칸
 * @param speed      거리가 뒤로 흐르는 속도(블록/초)
 * @param turn       모델의 앞(+z)을 바라보는 방향에 맞추는 회전(도)
 * @param brightness 모델의 밝기 (0~15). 칸의 실제 밝기와 상관없이 보인다
 * @param eye        승객의 눈 위치
 * @param traffic    옆 차로의 차. 거리와 같은 자리에서 저마다의 속도로 흐른다
 * @param fade       화면이 어두워졌다 밝아지는 연출
 * @param night      밤 모델을 쓰는 시각
 */
public record TaxiScene(List<Station> normal, List<Station> vip, Station preview, double speed, float turn, int brightness, Eye eye, Part cabin,
                        Part sky, Street street, List<Traffic> traffic, Fade fade, Night night) {
    private static final int TICKS_PER_SECOND = 20;

    /** 기준점에서 오른쪽, 위, 앞으로 떨어진 거리(블록). */
    public record Eye(double right, double up, double forward) {
    }

    /** 모델 하나: CraftEngine 아이템과 기준점에서 앞·위로 떨어진 거리, 배율. */
    public record Part(String item, double forward, double up, float scale) {
    }

    /** 이어 붙인 거리 조각. {@code part}의 forward는 전체를 앞뒤로 옮기는 값이다. */
    public record Street(Part part, double length, int count) {
        /** 조각이 움직이는 범위: 앞 {@code reach}에서 뒤 {@code reach}까지. */
        public double reach() {
            return length * count / 2;
        }
    }

    /** 한 줄로 흐르는 차. {@code speed}는 뒤로 흐르는 속도(블록/초)다. */
    public record Traffic(String item, double speed) {
    }

    /**
     * 앞 {@code reach}에서 뒤 {@code reach}까지 되풀이해 흐르는 모델.
     *
     * @param speed 뒤로 흐르는 속도(블록/초)
     */
    public record Flow(Part part, double speed, double reach) {
        /** 앞 {@code at}에 있는 조각이 뒤 끝까지 가는 데 걸리는 틱. */
        public double ticksToEnd(double at) {
            return (at + reach) / speed * TICKS_PER_SECOND;
        }

        /** 뒤 끝까지 {@code ticks}틱 남은 조각의 자리. {@link #ticksToEnd}를 거꾸로 센다. */
        public double offset(double ticks) {
            return ticks * speed / TICKS_PER_SECOND - reach;
        }
    }

    /** @param text 화면을 덮을 제목(MiniMessage). 비어 있으면 어두워지지 않는다 */
    public record Fade(int ticks, String text) {
        public boolean on() {
            return ticks > 0 && !text.isEmpty();
        }
    }

    /** 월드 시각이 from부터 to 전까지면 아이템 이름 뒤에 suffix를 붙인다. */
    public record Night(String suffix, int from, int to) {
        public boolean at(long time) {
            return from <= to ? time >= from && time < to : time >= from || time < to;
        }
    }

    public TaxiScene {
        normal = List.copyOf(normal);
        vip = List.copyOf(vip);
        traffic = List.copyOf(traffic);
    }

    /** {@code index}번째 거리 조각이 처음 놓이는 자리(앞으로 떨어진 거리). 0번이 가장 앞이다. */
    public double start(int index) {
        return street.reach() - street.length() * index;
    }

    /** 흐르는 모델 전부: 거리와 옆 차로의 차. 차는 아이템과 속도만 거리와 다르다. */
    public List<Flow> flows() {
        var road = street.part();
        return Stream.concat(Stream.of(new Flow(road, speed, street.reach())),
                traffic.stream().map(car -> new Flow(new Part(car.item(), road.forward(), road.up(), road.scale()), car.speed(), street.reach())))
                .toList();
    }
}
