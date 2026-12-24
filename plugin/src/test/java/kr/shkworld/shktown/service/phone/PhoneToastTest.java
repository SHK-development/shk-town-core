package kr.shkworld.shktown.service.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** 폰 안내 창 (PM 2026-12-22): 한 줄 한글 14자(ASCII 반 칸), 최대 3줄, 받은 뒤 지난 초. */
class PhoneToastTest {
    @Test
    void wrapsAtWordsWithHalfWidthAscii() {
        assertEquals(List.of("크레딧 50 CD가 부족합니다.", "충전 후 다시 시도하세요."),
                PhoneText.wrap("크레딧 50 CD가 부족합니다. 충전 후 다시 시도하세요.", PhoneToast.LINES));
        assertEquals(List.of("가나다라마바사아자차카타파하", "거너"), PhoneText.wrap("가나다라마바사아자차카타파하거너", PhoneToast.LINES), "긴 낱말은 글자로 자른다");
    }

    @Test
    void longTextEndsWithEllipsisOnThirdLine() {
        var lines = PhoneText.wrap("가나다라마바사아자차카타파하".repeat(4), PhoneToast.LINES);
        assertEquals(3, lines.size());
        assertTrue(lines.get(2).endsWith("…"));
        assertTrue(lines.get(2).codePoints().count() <= 14);
    }

    /** 공지 본문처럼 사람이 나눈 줄은 지키고, 없는 줄은 빈 값이다. */
    @Test
    void lineKeepsAuthorsLineBreaks() {
        var body = "점검 안내\n\n밤 11시에 시작합니다";
        assertEquals("점검 안내", PhoneText.line(body, 6, 1));
        assertEquals("", PhoneText.line(body, 6, 2));
        assertEquals("밤 11시에 시작합니다", PhoneText.line(body, 6, 3));
        assertEquals("", PhoneText.line(body, 6, 4));
        assertEquals("점검 안내", PhoneText.line(body, 2, 1));
        assertEquals("…", PhoneText.line(body, 2, 2), "남은 줄이 있으면 마지막 줄에 표시한다");
    }

    @Test
    void messagesSendRecordsForPlayersAndAgeCounts() {
        var now = new long[]{1_000_000};
        var clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now[0]); }
        };
        var toast = new PhoneToast(clock);
        var messages = Messages.defaults();
        var recorded = new java.util.ArrayList<UUID>();
        messages.onSent((who, message) -> {
            recorded.add(who);
            toast.sent(who, "플레이어만 쓸 수 있습니다.");   // 서버에서는 PlainTextComponentSerializer가 글자로 바꾼다
        });
        var id = UUID.randomUUID();
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> id;
                    case "hashCode" -> 1;
                    case "equals" -> p == a[0];
                    default -> null;
                });
        assertEquals("", toast.placeholder(player, "msg_age"), "받은 안내가 없으면 빈 값");
        messages.send(player, "common.player-only");
        assertEquals(List.of(id), recorded, "Messages.send는 받는 플레이어를 알린다");
        assertEquals("0", toast.placeholder(player, "msg_age"));
        assertTrue(!toast.placeholder(player, "msg_line_1").isEmpty());
        now[0] += 7_000;
        assertEquals("7", toast.placeholder(player, "msg_age"));
        assertEquals("", toast.placeholder(player, "msg_line_3"));
        assertEquals(null, toast.placeholder((OfflinePlayer) player, "msg_other"));
    }

    /** 개발자 2026-12-23: 라이센스 구매 안내가 넓은 창에서 세 줄에 잘렸다. */
    @Test
    void wideAndTallBoxesShowTheWholeMessage() {
        var toast = new PhoneToast(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var id = UUID.randomUUID();
        var text = "감정 라이센스 구매 재료가 부족합니다: 고장난 시계 0/1, 고장난 카메라 0/1, 고장난 휴대전화 0/1, 렌즈 0/3. 1,000,000원은 빠지지 않았습니다.";
        toast.sent(id, text);
        var player = (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(), new Class<?>[]{OfflinePlayer.class},
                (p, m, a) -> m.getName().equals("getUniqueId") ? id : null);
        assertEquals(text, joined(toast, player, "msg_wide_4_", 4));
        assertEquals(text, joined(toast, player, "msg_phone_6_", 6));
        assertTrue(toast.placeholder(player, "msg_wide_3_3").endsWith("…"), "줄 수를 넘으면 마지막 줄에 표시한다");
        assertEquals("", toast.placeholder(player, "msg_wide_3_4"));
    }

    private static String joined(PhoneToast toast, OfflinePlayer player, String key, int lines) {
        return java.util.stream.IntStream.rangeClosed(1, lines).mapToObj(n -> toast.placeholder(player, key + n))
                .filter(line -> !line.isEmpty()).collect(java.util.stream.Collectors.joining(" "));
    }

    /** 개발자 제보 2026-12-24: 창고 NPC의 거절이 다음에 연 NPC의 창에 보였다. */
    @Test
    void clickingInTheWorldDropsWhatCameBefore() {
        var now = new long[]{1_000_000};
        var toast = new PhoneToast(new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now[0]); }
        });
        var id = UUID.randomUUID();
        var player = (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(), new Class<?>[]{OfflinePlayer.class},
                (p, m, a) -> m.getName().equals("getUniqueId") ? id : null);
        toast.sent(id, "공무원만 쓸 수 있습니다.");
        now[0] += 50;
        toast.clicked(id);
        assertEquals("0", toast.placeholder(player, "msg_age"), "같은 클릭에서 온 안내는 남는다");
        now[0] += 2_000;
        toast.clicked(id);
        assertEquals("", toast.placeholder(player, "msg_age"));
        toast.sent(id, "구매했습니다.");
        assertEquals("구매했습니다.", toast.placeholder(player, "msg_line_1"));
    }

    /** 한 번 누른 결과로 이어 온 안내만 붙인다. 다시 눌러 온 안내는 앞의 것을 갈아치운다 (개발자 2026-12-24: 안내가 한 박자 늦다). */
    @Test
    void onlyMessagesOfOneClickAreJoined() {
        var now = new long[]{1_000_000};
        var toast = new PhoneToast(new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now[0]); }
        });
        var id = UUID.randomUUID();
        var player = (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(), new Class<?>[]{OfflinePlayer.class},
                (p, m, a) -> m.getName().equals("getUniqueId") ? id : null);
        toast.sent(id, "견적: 100 CD");
        now[0] += 50;
        toast.sent(id, "30초 안에 확인");
        assertEquals("견적: 100 CD 30초 안에 확인", toast.placeholder(player, "msg_line_1"));
        assertEquals("", toast.placeholder(player, "msg_line_2"));
        now[0] += 300;
        toast.sent(id, "구매했습니다.");
        assertEquals("구매했습니다.", toast.placeholder(player, "msg_line_1"));
    }

    /** 같은 메뉴도 쪽마다 안내 칸이 다르거나 없다. 메뉴가 실제로 채운 칸으로 판단한다. */
    @Test
    void visibleOnlyInTheAreaTheMenuDraws() {
        var toast = new PhoneToast(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var id = UUID.randomUUID();
        var player = (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(), new Class<?>[]{OfflinePlayer.class},
                (p, m, a) -> m.getName().equals("getUniqueId") ? id : null);
        var text = "전문 라이센스 슬롯이 3칸이 됐습니다.";
        toast.sent(id, text);
        assertTrue(toast.visible(id, text, () -> toast.placeholder(player, "msg_phone_3_1")));
        assertTrue(!toast.visible(id, text, () -> toast.placeholder(player, "msg_phone_1_1")), "한 줄 칸에서는 잘린다");
        assertTrue(!toast.visible(id, text, () -> { }), "안내 칸이 없는 쪽");
        assertTrue(!toast.visible(id, "다른 안내", () -> toast.placeholder(player, "msg_phone_3_1")), "다른 안내로 바뀌었다");
        toast.sent(id, "남은 크레딧은 1,200 CD이고 다음 확장에는 2,400 CD가 듭니다. 확장은 되돌릴 수 없습니다.");
        assertTrue(!toast.visible(id, text, () -> toast.placeholder(player, "msg_phone_3_1")), "이어 붙은 안내까지 다 들어가야 한다");
    }

    @Test
    void fitsOnlyWhenNothingIsCut() {
        var text = "가나다라마바사아자차카타파하 가나다라마바사아자차카타파하";
        assertTrue(PhoneToast.fits(text, false, 2));
        assertTrue(!PhoneToast.fits(text, false, 1));
        assertTrue(!PhoneToast.fits(text, true, 1));
        assertTrue(PhoneToast.fits("짧은 안내", true, 1));
    }
}
