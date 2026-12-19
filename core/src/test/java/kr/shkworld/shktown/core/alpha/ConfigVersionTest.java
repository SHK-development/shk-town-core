package kr.shkworld.shktown.core.alpha;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 설정 버전 (POL-110 D): 해시·적용 값 문구·운영 감사 기록용 변경 키 문구. */
class ConfigVersionTest {
    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void hashIsTheFirstTwelveHexOfSha256() {
        // SHA-256("abc") = ba7816bf 8f01cfea 414140de 5dae2223 ...
        assertEquals("ba7816bf8f01", ConfigVersion.hashOf(bytes("abc")));
        assertEquals(ConfigVersion.HASH_LENGTH, ConfigVersion.hashOf(bytes("")).length());
    }

    @Test
    void sameBytesSameHashAndAnyChangeChangesIt() {
        assertEquals(ConfigVersion.hashOf(bytes("scale:\n  fishing: 1.0\n")), ConfigVersion.hashOf(bytes("scale:\n  fishing: 1.0\n")));
        assertNotEquals(ConfigVersion.hashOf(bytes("scale:\n  fishing: 1.0\n")), ConfigVersion.hashOf(bytes("scale:\n  fishing: 1.0 \n")),
                "주석·공백만 바뀌어도 파일은 달라진 것이다");
    }

    @Test
    void appliedTextIsSortedByKey() {
        var version = ConfigVersion.of("time.yml", bytes("x"), Map.of("mining", "1.0", "farming", "0.1", "daily-quest", "24h"));

        assertEquals("daily-quest=24h,farming=0.1,mining=1.0", version.appliedText());
    }

    @Test
    void appliedTextIsCutToTheColumnLength() {
        var many = new java.util.TreeMap<String, String>();
        for (int i = 0; i < 100; i++) {
            many.put("activity-number-" + i, "1.0");
        }

        assertEquals(ConfigVersion.MAX_APPLIED, ConfigVersion.of("time.yml", bytes("x"), many).appliedText().length());
    }

    @Test
    void storedContentIsCutButHashStaysOfTheWholeFile() {
        var big = "a".repeat(ConfigVersion.MAX_CONTENT + 10);
        var version = ConfigVersion.of("time.yml", bytes(big), Map.of());

        assertEquals(ConfigVersion.MAX_CONTENT, version.storedContent().length());
        assertEquals(ConfigVersion.hashOf(bytes(big)), version.sha256());
    }

    @Test
    void describeListsOnlyKeysWhoseValueDiffers() {
        var before = ConfigVersion.of("time.yml", bytes("old"), Map.of("farming", "1.0", "fishing", "1.0", "mining", "1.0"));
        var after = ConfigVersion.of("time.yml", bytes("new"), Map.of("farming", "0.1", "fishing", "1.0", "mining", "2.0"));

        assertEquals(after.sha256() + " farming=0.1, mining=2.0", after.describeAgainst(before));
        assertEquals(before.sha256() + " farming=1.0, mining=1.0", before.describeAgainst(after));
    }

    @Test
    void describeNamesAddedAndRemovedKeys() {
        var before = ConfigVersion.of("time.yml", bytes("old"), Map.of("farming", "1.0"));
        var after = ConfigVersion.of("time.yml", bytes("new"), Map.of("farming", "1.0", "cooking", "0.5"));

        assertEquals(after.sha256() + " cooking=0.5", after.describeAgainst(before));
        assertEquals(before.sha256() + " cooking=없음", before.describeAgainst(after));
    }

    @Test
    void describeIsJustTheHashWhenNothingAppliedChangedOrThereIsNoOther() {
        var same = Map.of("farming", "1.0");
        var before = ConfigVersion.of("time.yml", bytes("old # comment"), same);
        var after = ConfigVersion.of("time.yml", bytes("old # other comment"), same);

        assertEquals(after.sha256(), after.describeAgainst(before), "주석만 바뀐 경우");
        assertEquals(after.sha256(), after.describeAgainst(null), "이전 값을 모를 때");
    }

    @Test
    void describeFitsTheAuditColumn() {
        var left = new java.util.TreeMap<String, String>();
        var right = new java.util.TreeMap<String, String>();
        for (int i = 0; i < 100; i++) {
            left.put("activity-number-" + i, "1.0");
            right.put("activity-number-" + i, "2.0");
        }

        var text = ConfigVersion.of("time.yml", bytes("b"), right).describeAgainst(ConfigVersion.of("time.yml", bytes("a"), left));

        assertTrue(text.length() <= 500);
    }
}
