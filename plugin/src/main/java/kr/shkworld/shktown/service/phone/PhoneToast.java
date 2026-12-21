package kr.shkworld.shktown.service.phone;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.OfflinePlayer;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 폰 안내 창 (PM 2026-12-22, UI/UX 6fbb87a): 폰·상점 화면이 채팅을 가리므로 Core가 방금 보낸 안내(Messages.send)를 화면 안에 보여 준다.
 * PAPI {@code msg_line_1~3}(한 줄 한글 {@value #LINE_WIDTH}자, ASCII는 반 칸), {@code msg_age}(받은 뒤 지난 초, 없으면 빈 값).
 * 메뉴가 {@code msg_age <= 6}일 때만 보인다. 1초 안에 연달아 온 안내는 이어 붙인다(견적 두 줄 같은 경우).
 */
public final class PhoneToast {
    public static final String PREFIX = "msg_";
    static final double LINE_WIDTH = 14;
    static final int LINES = 3;
    private static final long JOIN_MILLIS = 1_000;
    /** 한참 지난 안내는 지운다(퇴장 처리 없이 맵이 커지지 않게). 메뉴는 6초까지만 쓴다. */
    private static final long KEEP_MILLIS = 60_000;

    private record Toast(String text, List<String> lines, long at) { }

    private final Clock clock;
    private final Map<UUID, Toast> toasts = new ConcurrentHashMap<>();

    public PhoneToast(Clock clock) {
        this.clock = clock;
    }

    /** Messages.onSent에 연결한다. 어느 스레드에서나 불린다. */
    public void sent(UUID player, Component message) {
        sent(player, PlainTextComponentSerializer.plainText().serialize(message));
    }

    /** 글자만 받는다 (테스트 클래스패스는 Adventure 버전이 섞여 PlainTextComponentSerializer를 못 쓴다). */
    void sent(UUID player, String plain) {
        var text = plain.replace('\n', ' ').strip();
        if (text.isEmpty()) {
            return;
        }
        long now = clock.millis();
        toasts.compute(player, (id, previous) -> {
            var joined = previous != null && now - previous.at() < JOIN_MILLIS ? previous.text() + " " + text : text;
            return new Toast(joined, wrap(joined), now);
        });
        toasts.entrySet().removeIf(entry -> now - entry.getValue().at() > KEEP_MILLIS);
    }

    /** {@code msg_line_<n>}, {@code msg_age}. 다른 키는 null. */
    public String placeholder(OfflinePlayer player, String params) {
        var toast = toasts.get(player.getUniqueId());
        if (params.equals("msg_age")) {
            return toast == null ? "" : String.valueOf((clock.millis() - toast.at()) / 1000);
        }
        if (!params.startsWith("msg_line_")) {
            return null;
        }
        int n;
        try {
            n = Integer.parseInt(params.substring("msg_line_".length()));
        } catch (NumberFormatException e) {
            return null;
        }
        if (n < 1 || n > LINES) {
            return null;
        }
        return toast == null || n > toast.lines().size() ? "" : toast.lines().get(n - 1);
    }

    /** 한글 등은 1칸, ASCII는 0.5칸. */
    static double width(int codePoint) {
        return codePoint < 0x80 ? 0.5 : 1;
    }

    /**
     * 띄어쓰기 단위로 {@value #LINE_WIDTH}칸씩 나눈다. 한 줄보다 긴 낱말은 글자 단위로 자른다.
     * {@value #LINES}줄을 넘으면 마지막 줄 끝을 "…"로 줄인다.
     */
    static List<String> wrap(String text) {
        var lines = new ArrayList<String>();
        var line = new StringBuilder();
        double used = 0;
        for (var word : text.split(" +")) {
            double wordWidth = word.codePoints().mapToDouble(PhoneToast::width).sum();
            double needed = line.isEmpty() ? wordWidth : used + width(' ') + wordWidth;
            if (needed <= LINE_WIDTH) {
                if (!line.isEmpty()) {
                    line.append(' ');
                }
                line.append(word);
                used = needed;
                continue;
            }
            if (!line.isEmpty()) {
                lines.add(line.toString());
                line.setLength(0);
                used = 0;
            }
            // 줄보다 긴 낱말은 글자 단위로 자른다.
            for (var it = word.codePoints().iterator(); it.hasNext(); ) {
                int cp = it.next();
                if (used + width(cp) > LINE_WIDTH) {
                    lines.add(line.toString());
                    line.setLength(0);
                    used = 0;
                }
                line.appendCodePoint(cp);
                used += width(cp);
            }
        }
        if (!line.isEmpty()) {
            lines.add(line.toString());
        }
        if (lines.size() <= LINES) {
            return List.copyOf(lines);
        }
        var last = new StringBuilder();
        double lastWidth = 0;
        for (var it = lines.get(LINES - 1).codePoints().iterator(); it.hasNext(); ) {
            int cp = it.next();
            if (lastWidth + width(cp) > LINE_WIDTH - 1) {
                break;
            }
            last.appendCodePoint(cp);
            lastWidth += width(cp);
        }
        var kept = new ArrayList<>(lines.subList(0, LINES - 1));
        kept.add(last.toString().stripTrailing() + "…");
        return List.copyOf(kept);
    }
}
