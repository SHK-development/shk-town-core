package kr.shkworld.shktown.core.civil;

import kr.shkworld.shktown.core.location.LocationRegistry;

import java.util.List;
import java.util.Set;

/**
 * 경찰 기능의 설정 규칙 (civil-service.md 3-3, CIVIL-REQ-025·027·028·029). {@code civil-service.yml}의 {@code police} 구역.
 * Bukkit을 모른다: 효과 이름·위치 키·아이템 ID는 문자열로 들고, 실제 해석은 plugin이 한다.
 *
 * @param agency    이 규칙이 붙는 기관 ID (기본 {@code police})
 * @param clockAtHq 일반 경찰이 본부에서만 직접 출퇴근하는가 (CIVIL-REQ-004). 등록한 본부가 없으면 어디서나 한다
 */
public record PoliceRules(String agency, Sprint sprint, Equipment equipment, EmergencyArmory emergencyArmory,
                          SystemCrime systemCrime, boolean clockAtHq) {
    public PoliceRules {
        if (agency == null || !agency.matches("[a-z0-9_]{1,24}")) {
            throw new IllegalArgumentException("police.agency는 영문 소문자·숫자·밑줄 1~24자: " + agency);
        }
    }

    /** 설정이 없을 때 쓰는 값. 기본 파일(civil-service.yml)과 같다. */
    public static PoliceRules defaults() {
        return new PoliceRules("police", new Sprint("speed", 1, 3, 30, 2, 500), new Equipment(
                Set.of("shktown:police_body_armor", "shktown:police_uniform_head", "shktown:police_uniform_top",
                        "shktown:police_uniform_legs", "shktown:police_uniform_feet", "shktown:police_uniform_outer",
                        "shktown:police_handcuff", "shktown:police_stun_gun", "shktown:police_taser",
                        "shktown:police_taser_cartridge", "shktown:police_baton", "shktown:police_pistol",
                        "shktown:police_pistol_ammo", "shktown:police_heavy_pistol", "shktown:police_heavy_pistol_ammo"),
                List.of("police_armory_hq", "police_armory_office"), true),
                new EmergencyArmory("emergency", 1), new SystemCrime(3), true);
    }

    /**
     * 전력질주 (CIVIL-REQ-025). 효과·시간은 [확정], {@code taps}와 {@code tapWindowMs}는 원문이 "개발 단계에서 결정"이라 [임시값].
     *
     * @param effect          포션 효과 이름(소문자 키, 예: {@code speed})
     * @param amplifier       효과 단계 (0 = I, 1 = II)
     * @param seconds         효과 지속 시간
     * @param cooldownSeconds 효과가 끝난 뒤 다시 쓸 수 없는 시간
     * @param taps            Shift를 이만큼 연달아 눌러야 한다
     * @param tapWindowMs     연달아 누른 것으로 보는 시간 안
     */
    public record Sprint(String effect, int amplifier, int seconds, int cooldownSeconds, int taps, long tapWindowMs) {
        public Sprint {
            if (effect == null || !effect.matches("[a-z0-9_.:]{1,40}")) {
                throw new IllegalArgumentException("police.sprint.effect는 소문자 효과 이름: " + effect);
            }
            if (amplifier < 0 || amplifier > 255 || seconds < 1 || seconds > 600 || cooldownSeconds < 0 || taps < 2
                    || taps > 10 || tapWindowMs < 100 || tapWindowMs > 5000) {
                throw new IllegalArgumentException("police.sprint 값이 범위를 벗어났습니다: amplifier 0~255, seconds 1~600, "
                        + "cooldown-seconds 0 이상, taps 2~10, tap-window-ms 100~5000");
            }
        }

        public long durationMs() {
            return seconds * 1000L;
        }

        /** 한 번 쓴 뒤 다시 쓸 수 있을 때까지: 효과 시간 + 대기 시간. */
        public long totalMs() {
            return durationMs() + cooldownSeconds * 1000L;
        }
    }

    /** 장비를 두려는 곳의 종류. */
    public enum Place {
        /** 본인 인벤토리·장비 칸과 임시 조작 창: 지니고 다니는 것이지 보관이 아니다. */
        CARRY,
        /** 경찰 무기고. */
        ARMORY,
        /** 그 밖의 모든 보관 공간: 개인 창고·창고지기·프리미엄 창고·엔더 상자·일반 상자 등. */
        STORAGE
    }

    public enum Verdict { ALLOW, CANCEL, CANCEL_AND_KICK }

    /**
     * 장비 보관 제한 (CIVIL-REQ-027). {@code items}가 비어 있으면 아무것도 막지 않는다.
     *
     * @param items     경찰 장비 CraftEngine ID. 퇴근 때 일반 경찰의 인벤토리에서 없어진다 (CIVIL-REQ-022 off-duty-items에 더해짐)
     * @param armories  무기고 위치 키: locations.yml의 지점·구역 ID
     * @param kickChief 청장도 강제 퇴장시키는가. 원문은 청장이 대상인지 말하지 않는다 [미정]. false면 이동만 취소한다
     */
    public record Equipment(Set<String> items, List<String> armories, boolean kickChief) {
        public Equipment {
            items = Set.copyOf(items);
            armories = List.copyOf(armories);
            for (var key : armories) {
                if (!LocationRegistry.validId(key)) {
                    throw new IllegalArgumentException("police.equipment.armories의 위치 키가 올바르지 않습니다: " + key);
                }
            }
        }

        /**
         * 이 블록이 경찰 무기고인가: {@code armories}의 위치 키가 locations.yml에서 지점이면 그 지점이 있는 블록, 구역이면 그 구역
         * 안이다. 키가 레지스트리에 없으면 맞지 않는다 ({@link #unknownArmories}로 미리 알 수 있다).
         */
        public boolean isArmory(LocationRegistry registry, String world, int x, int y, int z) {
            for (var key : armories) {
                if (registry.point(key).filter(p -> p.world().equals(world) && Math.floor(p.x()) == x
                        && Math.floor(p.y()) == y && Math.floor(p.z()) == z).isPresent()
                        || registry.zone(key).filter(zone -> zone.contains(world, x, y, z)).isPresent()) {
                    return true;
                }
            }
            return false;
        }

        /** locations.yml에 없는 무기고 키 (설정 점검용). */
        public List<String> unknownArmories(LocationRegistry registry) {
            return armories.stream().filter(key -> registry.point(key).isEmpty() && registry.zone(key).isEmpty()).toList();
        }

        public boolean isEquipment(String itemId) {
            return itemId != null && items.contains(itemId);
        }

        /**
         * {@code itemId}를 {@code destination}에 두는 것을 허용하는가. 장비는 무기고에만 보관한다: 무기고와 지니고 다니기는
         * 허용하고, 그 밖의 보관 공간은 이동을 취소하고 그 플레이어를 퇴장시킨다. 청장은 무기고 사이에서 장비를 직접
         * 운반할 수 있으므로 지니는 것은 언제나 허용된다. 장비가 아닌 아이템은 이 규칙과 관계없다.
         */
        public Verdict check(String itemId, Place destination, boolean chief) {
            if (!isEquipment(itemId) || destination != Place.STORAGE) {
                return Verdict.ALLOW;
            }
            return chief && !kickChief ? Verdict.CANCEL : Verdict.CANCEL_AND_KICK;
        }
    }

    /**
     * 비상 무기고 (CIVIL-REQ-028).
     *
     * @param requiredLevel 개방할 수 있는 위험 단계 코드 (alert-levels). 폐쇄는 단계와 관계없이 할 수 있다
     * @param maxGrade      개방·폐쇄할 수 있는 가장 낮은 직급의 급 번호 (치안정감 = 1급, 그보다 높은 급 포함)
     */
    public record EmergencyArmory(String requiredLevel, int maxGrade) {
        public EmergencyArmory {
            if (requiredLevel == null || requiredLevel.isBlank() || maxGrade < 0 || maxGrade > 7) {
                throw new IllegalArgumentException("police.emergency-armory 값이 올바르지 않습니다: " + requiredLevel + ", "
                        + maxGrade);
            }
        }

        /** 이 직급(급 번호)이 개방·폐쇄할 수 있는가: 치안정감 이상. */
        public boolean mayOperate(int grade) {
            return grade <= maxGrade;
        }
    }

    /** 시스템 범죄 인원 조건 (CIVIL-REQ-029): 출근 경찰(청장 포함)이 {@code minOnDuty}명 이상일 때만 시작할 수 있다. */
    public record SystemCrime(int minOnDuty) {
        public SystemCrime {
            if (minOnDuty < 0) {
                throw new IllegalArgumentException("police.system-crime.min-on-duty는 0 이상: " + minOnDuty);
            }
        }
    }

    /** 지금 출근 경찰 수로 시스템 범죄를 시작할 수 있는가. 시작한 뒤 인원이 줄어도 진행 중인 범죄에는 쓰지 않는다. */
    public boolean canStartSystemCrime(int onDuty) {
        return onDuty >= systemCrime.minOnDuty();
    }
}
