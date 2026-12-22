package kr.shkworld.shktown.core.transit;

/**
 * 정류장에 서는 버스와 택시 승차장 표지판의 모양과 자리 (transit.yml {@code objects}). 등록 지점에서 바라보던 방향이
 * 도로 쪽이므로 그 앞에 놓는다.
 *
 * @param viewDistance 이 거리(블록) 안에 플레이어가 있을 때만 표시한다
 * @param sideGap      한 정류장에 버스가 여러 대 설 때 옆으로 벌리는 간격(블록)
 */
public record TransitObjects(double viewDistance, double sideGap, Look bus, Look taxiStand) {
    /**
     * @param item        보여 줄 아이템 (바닐라 재질 또는 CraftEngine 아이템 ID)
     * @param scaleX      아이템 표시 배율. z는 {@code turn}이 0일 때 바라보는 방향이다
     * @param forward     지점에서 앞으로 놓는 거리(블록)
     * @param up          지점 높이에서 모델 중심까지의 높이(블록)
     * @param turn        모델을 돌리는 각도. 90이면 z 방향이 도로를 따라간다
     * @param clickWidth  우클릭 범위의 폭과 높이(블록)
     */
    public record Look(String item, float scaleX, float scaleY, float scaleZ, double forward, double up, float turn,
                       float clickWidth, float clickHeight) {
    }

    /** 놓을 자리. {@code y}는 지점 높이 그대로다. */
    public record Spot(double x, double y, double z, float yaw) {
    }

    public static final TransitObjects DEFAULT = new TransitObjects(48, 5,
            new Look("shktown:transit_bus_north", 2.4f, 2.6f, 4.6f, 3.5, 1.3, 90, 3.6f, 2.6f),
            new Look("shktown:transit_taxi_stand", 1.2f, 2.0f, 0.3f, 1.5, 1.0, 0, 1.2f, 2.0f));

    /** @param slot 나란히 선 {@code count}대 중 0부터 시작하는 순번. 바라보는 방향의 왼쪽부터 놓는다 */
    public Spot spot(Station station, Look look, int slot, int count) {
        double yaw = Math.toRadians(station.yaw());
        double side = (slot - (count - 1) / 2.0) * sideGap;
        return new Spot(station.x() - Math.sin(yaw) * look.forward() - Math.cos(yaw) * side, station.y(),
                station.z() + Math.cos(yaw) * look.forward() - Math.sin(yaw) * side, station.yaw());
    }
}
