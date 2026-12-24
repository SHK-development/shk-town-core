package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnCommandLine.Request;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** /전당포 명령줄: 형식이 맞는 것만 요청이 되고, 아이템은 네임스페이스를 뺀 이름이나 전체 ID로 찾는다. */
class PawnCommandLineTest {
    @Test
    void parsesSellWithOneOrAll() {
        assertEquals(new Request.Sell("recycling_phone", false), PawnCommandLine.parse(new String[]{"판매", "recycling_phone", "1"}));
        assertEquals(new Request.Sell("recycling_phone", true), PawnCommandLine.parse(new String[]{"판매", "recycling_phone", "전부"}));
    }

    @Test
    void parsesExchangeAndOpen() {
        assertEquals(new Request.Exchange("abc-123"), PawnCommandLine.parse(new String[]{"교환", "abc-123"}));
        assertEquals(new Request.Open("theft_vinyl_bag"), PawnCommandLine.parse(new String[]{"개봉", "theft_vinyl_bag"}));
    }

    @Test
    void parsesBuy() {
        assertEquals(Request.BuyMagnifier.INSTANCE, PawnCommandLine.parse(new String[]{"구매", "돋보기"}));
        assertEquals(Request.BuyLicense.INSTANCE, PawnCommandLine.parse(new String[]{"구매", "라이센스"}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"구매"}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"구매", "돋보기", "5"}), "수량은 고를 수 없다");
    }

    @Test
    void everythingElseIsUsage() {
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"판매", "x"}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"판매", "x", "2"}), "수량은 1이나 전부만");
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"판매", "x", "-1"}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"판매", "x", "전부", "y"}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"교환"}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"교환", " "}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"교환", "a".repeat(65)}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"개봉"}));
        assertEquals(Request.Usage.INSTANCE, PawnCommandLine.parse(new String[]{"구매", "x"}));
    }

    @Test
    void resolvesShortAndFullIds() {
        var known = List.of("shktown:recycling_phone", "shktown:recycling_battery");
        assertEquals(Optional.of("shktown:recycling_phone"), PawnCommandLine.resolve(known, "recycling_phone"));
        assertEquals(Optional.of("shktown:recycling_phone"), PawnCommandLine.resolve(known, "SHKTOWN:Recycling_Phone"));
        assertEquals(Optional.empty(), PawnCommandLine.resolve(known, "recycling"));
        assertEquals(Optional.empty(), PawnCommandLine.resolve(known, ""));
        assertEquals("recycling_phone", PawnCommandLine.shortId("shktown:recycling_phone"));
        assertEquals("plain", PawnCommandLine.shortId("plain"));
    }
}
