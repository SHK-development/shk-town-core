package kr.shkworld.shktown.core.time;

/** 대기시간을 사람이 읽는 말로: 1분 미만은 "30초", 딱 떨어지면 "5분", 아니면 "1분 30초". */
public final class DurationText {
    private DurationText() {}

    public static String ofSeconds(long seconds) {
        long total = Math.max(0, seconds);
        long minutes = total / 60;
        long rest = total % 60;
        if (minutes == 0) {
            return rest + "초";
        }
        return rest == 0 ? minutes + "분" : minutes + "분 " + rest + "초";
    }
}
