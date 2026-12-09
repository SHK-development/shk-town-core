package kr.shkworld.shktown.listener.living;

/** 남은 시간 표기: 60분 미만은 mm:ss, 1시간 이상은 h:mm:ss. */
public final class ClockText {
    private ClockText() {}

    public static String format(long seconds) {
        long total = Math.max(0, seconds);
        long hours = total / 3600;
        long minutes = total % 3600 / 60;
        long rest = total % 60;
        return hours > 0 ? "%d:%02d:%02d".formatted(hours, minutes, rest) : "%02d:%02d".formatted(minutes, rest);
    }
}
