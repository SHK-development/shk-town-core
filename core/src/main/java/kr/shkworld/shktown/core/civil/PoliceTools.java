package kr.shkworld.shktown.core.civil;

import java.util.List;

/**
 * 경찰이 손에 들고 쓰는 도구의 설정 (civil-service.md CIVIL-REQ-031·032). {@code civil-service.yml}의 {@code police.tools} 구역.
 *
 * @param cooldownSeconds 전기충격기와 테이저건이 함께 쓰는 재사용 대기시간
 * @param helplessSeconds 맞은 사람이 무방비로 움직이지 못하는 시간
 */
public record PoliceTools(int cooldownSeconds, int helplessSeconds, StunGun stunGun, Taser taser, Handcuff handcuff) {
    public PoliceTools {
        if (cooldownSeconds < 1 || cooldownSeconds > 600 || helplessSeconds < 1 || helplessSeconds > 60) {
            throw new IllegalArgumentException("police.tools 값이 범위를 벗어났습니다: cooldown-seconds 1~600, helpless-seconds 1~60");
        }
    }

    /** 설정이 없을 때 쓰는 값. 기본 파일(civil-service.yml)과 같다. */
    public static PoliceTools defaults() {
        return new PoliceTools(5, 2, new StunGun("shktown:police_stun_gun", 2, 10),
                new Taser("shktown:police_taser", "shktown:police_taser_cartridge", 15, 2),
                new Handcuff("shktown:police_handcuff", 60,
                        List.of("shktown:theft_vinyl_bag", "shktown:theft_small_goods", "shktown:theft_medium_goods")));
    }

    /**
     * 전기충격기: 누르는 즉시 맞았는지 정한다.
     *
     * @param range 닿는 거리(블록)
     * @param uses  이만큼 쓰면 사라진다
     */
    public record StunGun(String item, double range, int uses) {
        public StunGun {
            if (!(range > 0 && range <= 10) || uses < 1 || uses > 10_000) {
                throw new IllegalArgumentException("police.tools.stun-gun 값이 범위를 벗어났습니다: range 10 이하, uses 1~10000");
            }
        }
    }

    /**
     * 테이저건: 카트리지 1개로 투사체 1발을 쏜다.
     *
     * @param range 투사체가 날아가는 최대 거리(블록)
     * @param speed 투사체 속도(블록/틱)
     */
    public record Taser(String item, String cartridge, double range, double speed) {
        public Taser {
            if (!(range > 0 && range <= 100) || !(speed > 0 && speed <= 10)) {
                throw new IllegalArgumentException("police.tools.taser 값이 범위를 벗어났습니다: range 100 이하, speed 10 이하");
            }
        }
    }

    /**
     * 수갑: 1회용.
     *
     * @param holdSeconds 체포된 사람이 움직이지 못하는 시간
     * @param confiscate  체포할 때 없애는 도난품 CraftEngine ID
     */
    public record Handcuff(String item, int holdSeconds, List<String> confiscate) {
        public Handcuff {
            confiscate = List.copyOf(confiscate);
            if (holdSeconds < 0 || holdSeconds > 3600) {
                throw new IllegalArgumentException("police.tools.handcuff.hold-seconds는 0~3600입니다: " + holdSeconds);
            }
        }
    }
}
