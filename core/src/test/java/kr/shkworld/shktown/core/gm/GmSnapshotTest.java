package kr.shkworld.shktown.core.gm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GmSnapshotTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final long NOW = ZonedDateTime.of(2026, 12, 19, 12, 0, 0, 0, SEOUL).toInstant().toEpochMilli();

    static GmSnapshot snapshot() {
        return snapshot(Set.of());
    }

    static GmSnapshot snapshot(Set<String> failed) {
        return new GmSnapshot(true, OptionalLong.of(NOW), OptionalLong.of(1_234_567), OptionalLong.of(1_200_000),
                OptionalLong.of(30), OptionalLong.of(NOW + 86_400_000L),
                Map.of("fishing", new GmSnapshot.Life(3, 120)),
                Map.of("cooking", new GmSnapshot.Professional("준2급", 40, true)),
                2, 3, List.of("요리", "감정"), "police", "순경", Map.of("hunger", 74.6), failed);
    }

    private static String value(GmSnapshot snapshot, String key) {
        return snapshot.value(key, SEOUL, NOW);
    }

    @Test
    void moneyFollowsWonFormat() {
        var snapshot = snapshot();

        assertEquals("1,234,567", value(snapshot, "balance"));
        assertEquals("1234567", value(snapshot, "balance_raw"));
        assertEquals("1,200,000", value(snapshot, "ledger"));
        assertEquals("30", value(snapshot, "credit"));
    }

    @Test
    void premiumShowsStateAndExpiry() {
        var snapshot = snapshot();

        assertEquals("이용 중", value(snapshot, "premium"));
        assertEquals("2026-12-20 12:00", value(snapshot, "premium_until"));
        assertEquals("만료", snapshot.value("premium", SEOUL, NOW + 2 * 86_400_000L));
    }

    @Test
    void noPremiumRowIsNone() {
        var none = new GmSnapshot(false, OptionalLong.empty(), OptionalLong.empty(), OptionalLong.empty(),
                OptionalLong.empty(), OptionalLong.empty(), Map.of(), Map.of(), 0, 0, List.of(), "", "", Map.of(),
                Set.of());

        assertEquals("없음", value(none, "premium"));
        assertEquals("", value(none, "premium_until"));
        assertEquals("오프라인", value(none, "online"));
        assertEquals("", value(none, "last_seen"));
    }

    @Test
    void licensesCivilAndVitals() {
        var snapshot = snapshot();

        assertEquals("3급 (120)", value(snapshot, "life_fishing"));
        assertEquals("3", value(snapshot, "life_fishing_grade"));
        assertEquals("120", value(snapshot, "life_fishing_xp"));
        assertEquals("", value(snapshot, "life_mining"));
        assertEquals("준2급 (40) 장착", value(snapshot, "pro_cooking"));
        assertEquals("준2급", value(snapshot, "pro_cooking_grade"));
        assertEquals("true", value(snapshot, "pro_cooking_active"));
        assertEquals("2/3", value(snapshot, "pro_slots"));
        assertEquals("요리, 감정", value(snapshot, "pro_equipped"));
        assertEquals("police", value(snapshot, "civil_agency"));
        assertEquals("순경", value(snapshot, "civil_rank"));
        assertEquals("75", value(snapshot, "vital_hunger"));
        assertEquals("", value(snapshot, "vital_thirst"));
    }

    @Test
    void failedSectionsAreEmptyNotZero() {
        var snapshot = snapshot(Set.of(GmSnapshot.BALANCE, GmSnapshot.LIFE, GmSnapshot.PROFESSIONAL, GmSnapshot.CIVIL,
                GmSnapshot.PREMIUM, GmSnapshot.VITALS, GmSnapshot.CREDIT, GmSnapshot.LEDGER));

        for (var key : List.of("balance", "balance_raw", "ledger", "credit", "premium", "premium_until",
                "life_fishing", "pro_cooking", "pro_slots", "pro_equipped", "civil_agency", "civil_rank",
                "vital_hunger")) {
            assertEquals("", value(snapshot, key), key);
        }
    }

    @Test
    void unknownKeyIsNull() {
        assertNull(value(snapshot(), "nope"));
        assertNull(value(snapshot(), ""));
    }
}
