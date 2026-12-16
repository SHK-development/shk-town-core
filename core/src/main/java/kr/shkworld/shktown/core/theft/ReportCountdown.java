package kr.shkworld.shktown.core.theft;

/**
 * 범죄자 한 명의 시설 한 곳에 대한 경찰 신고 대기시간 (절도 기획서 §3.타). 실제 시간과 미니게임 결과만큼 줄고, 0 이하가 되면
 * 한 번 신고한다. 신고 뒤의 추가 절도는 그때마다 재신고한다. 메인 스레드에서만 쓴다.
 */
public final class ReportCountdown {
    private long deadline;
    private boolean reported;

    /** @param delay 최초 신고 대기시간. 0이면 즉시 신고 대상(타인이 연 시설). */
    public ReportCountdown(long delay, long now) {
        deadline = now + delay;
    }

    public boolean reported() {
        return reported;
    }

    public long remaining(long now) {
        return reported ? 0 : Math.max(0, deadline - now);
    }

    /** 미니게임 결과로 대기시간을 줄인다. */
    public void reduce(long millis) {
        if (!reported) {
            deadline -= millis;
        }
    }

    /** 대기시간이 다 됐고 아직 신고하지 않았으면 신고 처리하고 true (한 번만). */
    public boolean dueNow(long now) {
        if (reported || now < deadline) {
            return false;
        }
        reported = true;
        return true;
    }
}
