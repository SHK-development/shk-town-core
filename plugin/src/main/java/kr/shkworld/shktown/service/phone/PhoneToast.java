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
import java.util.regex.Pattern;

/**
 * 폰 안내 창 (PM 2026-12-22, UI/UX 6fbb87a): 폰·상점 화면이 채팅을 가리므로 Core가 방금 보낸 안내(Messages.send)를 화면 안에 보여 준다.
 * PAPI {@code msg_line_1~3}(한 줄 한글 {@value PhoneText#LINE_WIDTH}자, ASCII는 반 칸), {@code msg_age}(받은 뒤 지난 초, 없으면 빈 값).
 * 긴 안내가 잘리지 않도록 줄 수를 메뉴가 정하는 키도 있다: 폰은 {@code msg_phone_<줄 수>_<n>}, 넓은 창은
 * {@code msg_wide_<줄 수>_<n>}(한 줄 한글 {@value #WIDE_LINE_WIDTH}자). 줄 수를 넘으면 마지막 줄 끝이 "…"다.
 * 메뉴가 {@code msg_age <= 6}일 때만 보인다. 화면은 누를 때만 다시 그려지므로 안내가 오면 바로, 보일 시간이 지나면 다시 그리게 한다. 한 번 눌러 함께 온 안내는
 * 이어 붙이고, 그 뒤에 온 안내는 앞의 것을 바로 갈아치운다.
 */
public final class PhoneToast {
    public static final String PREFIX = "msg_";
    static final double LINE_WIDTH = 14;
    static final int LINES = 3;
    /** 안쪽 폭 216px인 안내 칸에 두 글꼴 모두 들어가는 칸 수. */
    static final double WIDE_LINE_WIDTH = 20;
    private static final Pattern SIZED = Pattern.compile("msg_(phone|wide)_([1-9])_([1-9])");
    /** 한 번 누른 결과로 보는 간격. 더 길면 연달아 누를 때 앞의 결과가 남아 한 박자 늦어 보인다. */
    private static final long SAME_CLICK_MILLIS = 150;
    /** 한참 지난 안내는 지운다(퇴장 처리 없이 맵이 커지지 않게). 메뉴는 6초까지만 쓴다. */
    private static final long KEEP_MILLIS = 60_000;
    /** 이 뒤에는 {@code msg_age}가 7이 되어 화면에서 사라진다. */
    public static final long SHOWN_TICKS = 20L * 7 + 5;

    private record Toast(String text, List<String> lines, long at) { }

    /** 화면에 그려진 안내 칸. {@code lines}가 0이면 그려지지 않았다. */
    private record Area(boolean wide, int lines) {
        private static final Area NONE = new Area(false, 0);
    }

    private final Clock clock;
    private final Map<UUID, Toast> toasts = new ConcurrentHashMap<>();
    /** {@link #visible}이 화면을 다시 그리는 동안만 있다. */
    private final Map<UUID, Area> drawn = new ConcurrentHashMap<>();

    public PhoneToast(Clock clock) {
        this.clock = clock;
    }

    /** Messages.onSent에 연결한다. 어느 스레드에서나 불린다. */
    public void sent(UUID player, Component message) {
        sent(player, PlainTextComponentSerializer.plainText().serialize(message));
    }

    /** 글자만 받는다 (테스트 클래스패스는 Adventure 버전이 섞여 PlainTextComponentSerializer를 못 쓴다). */
    void sent(UUID player, String plain) {
        var text = flat(plain);
        if (text.isEmpty()) {
            return;
        }
        long now = clock.millis();
        toasts.compute(player, (id, previous) -> {
            var joined = previous != null && now - previous.at() < SAME_CLICK_MILLIS ? previous.text() + " " + text : text;
            return new Toast(joined, PhoneText.wrap(joined, LINES), now);
        });
        toasts.entrySet().removeIf(entry -> now - entry.getValue().at() > KEEP_MILLIS);
    }

    /**
     * 블록이나 NPC를 클릭했다. 화면이 닫혀 있다는 뜻이므로 그전에 받은 안내는 이제 열릴 화면의 것이 아니다. 같은 클릭으로 방금 온 안내는
     * 남긴다 (클릭 한 번에 신호가 여러 번 온다).
     */
    public void clicked(UUID player) {
        long now = clock.millis();
        toasts.computeIfPresent(player, (id, toast) -> now - toast.at() > SAME_CLICK_MILLIS ? null : toast);
    }

    /**
     * 이 안내가 지금 열린 화면 안에 잘리지 않고 보이는가. 같은 메뉴도 쪽마다 안내 칸의 크기가 다르고 없는 쪽도 있어, 화면을 다시 그리게 해
     * 메뉴가 실제로 채운 칸을 본다. 메뉴는 숨긴 칸의 값을 묻지 않는다.
     *
     * @param redraw 열린 화면을 그 자리에서 다시 그린다. 열린 화면이 없으면 아무것도 하지 않는다
     */
    public boolean visible(UUID player, String notice, Runnable redraw) {
        drawn.put(player, Area.NONE);
        Area area;
        try {
            redraw.run();
        } finally {
            area = drawn.remove(player);
        }
        var toast = toasts.get(player);
        return area.lines() > 0 && toast != null && toast.text().contains(flat(notice)) && fits(toast.text(), area.wide(), area.lines());
    }

    private static String flat(String text) {
        return text.replace('\n', ' ').strip();
    }

    /** 안내가 {@code msg_(phone|wide)_<lines>_<n>} 칸 안에서 잘리지 않는가. */
    static boolean fits(String text, boolean wide, int lines) {
        return PhoneText.wrap(flat(text), lines + 1, wide ? WIDE_LINE_WIDTH : LINE_WIDTH).size() <= lines;
    }

    /** {@code msg_line_<n>}, {@code msg_age}. 다른 키는 null. */
    public String placeholder(OfflinePlayer player, String params) {
        var toast = toasts.get(player.getUniqueId());
        if (params.equals("msg_age")) {
            return toast == null ? "" : String.valueOf((clock.millis() - toast.at()) / 1000);
        }
        var sized = SIZED.matcher(params);
        if (sized.matches()) {
            var area = new Area(sized.group(1).equals("wide"), Integer.parseInt(sized.group(2)));
            drawn.replace(player.getUniqueId(), area);
            return toast == null ? "" : line(PhoneText.wrap(toast.text(), area.lines(), area.wide() ? WIDE_LINE_WIDTH : LINE_WIDTH),
                    Integer.parseInt(sized.group(3)));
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
        return toast == null ? "" : line(toast.lines(), n);
    }

    private static String line(List<String> lines, int n) {
        return n > lines.size() ? "" : lines.get(n - 1);
    }
}
