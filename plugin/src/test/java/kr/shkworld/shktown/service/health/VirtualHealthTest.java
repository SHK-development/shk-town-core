package kr.shkworld.shktown.service.health;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 공통 가상 체력 (POL-048·058): 기본 최대치, 0~최대 범위, HUD 값 형식 (UI-07: 구분 기호 없는 정수). */
class VirtualHealthTest {
    private final UUID player = UUID.randomUUID();

    @Test
    void startsAtMaximumAndStaysWithinRange() {
        var health = new VirtualHealth(VirtualHealth.DEFAULT_MAX);
        assertEquals(100, health.current(player), "기록이 없으면 최대치");
        health.set(player, 65);
        assertEquals(65, health.current(player));
        health.set(player, -10);
        assertEquals(0, health.current(player), "0 아래로 내려가지 않음");
        health.set(player, 150);
        assertEquals(100, health.current(player), "최대치를 넘지 않음");
        health.set(player, 40);
        health.forget(player);
        assertEquals(100, health.current(player), "저장하지 않음(정책 미결): 기록을 버리면 최대치");
    }

    @Test
    void fractionsAreShownRoundedUp() {
        var health = new VirtualHealth(100);
        health.set(player, 0.2);
        assertEquals(1, health.current(player), "0보다 크면 1 이상으로 보인다");
        assertEquals("1", health.placeholder(player, "health_current"), "UI: 소수 없는 정수 문자열");
        health.set(player, 29.8);
        assertEquals(30, health.current(player));
        assertEquals(29.8, health.value(player), 1e-9);
    }

    @Test
    void placeholdersAreAlwaysPresentForAPlayer() {
        var health = new VirtualHealth(100);
        assertEquals("100/100", health.placeholder(player, "health"));
        health.set(player, 80);
        assertEquals("80/100", health.placeholder(player, "health"));
        assertEquals("80", health.placeholder(player, "health_current"));
        assertEquals("100", health.placeholder(player, "health_max"));
        assertEquals("", health.placeholder(player, "health_unknown"));
    }

    @Test
    void bonusMaximumKeepsTheRatioAndDoesNotHeal() {
        var health = new VirtualHealth(100);
        health.bonus(player, 14);
        assertEquals("114/114", health.placeholder(player, "health"), "가득 찬 체력은 가득 찬 채로");
        health.set(player, 57);
        for (int i = 0; i < 100; i++) { // 장비를 벗었다 입기를 되풀이한다
            health.bonus(player, 0);
            assertEquals(50, health.value(player), 1e-6);
            health.bonus(player, 14);
        }
        assertEquals(57, health.value(player), 1e-6, "되풀이해도 회복되지 않는다");
        health.set(player, 200);
        assertEquals(114, health.value(player), "늘어난 최대치에서 멈춘다");
        assertEquals(100, health.max(), "공통 최대치는 그대로");
    }

    @Test
    void maximumMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new VirtualHealth(0));
    }
}
