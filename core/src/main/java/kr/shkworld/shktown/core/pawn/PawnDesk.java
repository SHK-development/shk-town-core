package kr.shkworld.shktown.core.pawn;

import java.util.HashSet;
import java.util.Set;

/**
 * 전당포 거래 순서 (아이템 → 돈). 모든 호출은 같은 스레드(서버 메인 스레드)에서 한다.
 *
 * <p>판매·뒷거래 공통 순서: 확인 → 아이템 회수 → 지급. 지급이 실패하면 회수한 아이템을 그대로 돌려준다. 회수하지 못하면
 * 지급하지 않는다. 같은 현금다발(고유 ID)은 한 번만 교환한다: 복제된 현금다발은 거절하고 아이템을 건드리지 않는다.
 */
public final class PawnDesk {
    /** 플레이어 소지품. */
    public interface Holdings {
        int count(String item);

        /** 정확히 {@code amount}개를 회수하면 true, 모자라면 아무것도 회수하지 않고 false. */
        boolean take(String item, int amount);

        /** 회수했던 아이템을 되돌린다. */
        void restore(String item, int amount);
    }

    /** 특정 현금다발 한 개를 회수·복원한다. */
    public interface Bundle {
        /** 그 현금다발이 아직 소지품에 있으면 회수하고 true. */
        boolean take();

        void restore();
    }

    /** 단일 지급 경로 (재원 미정: 발행/국고 결정 전까지 설정 하나로 바꿀 수 있게 한 곳에 모은다). */
    public interface Payout {
        boolean pay(long amount);
    }

    public sealed interface Result {
        record Sold(String item, int amount, long total) implements Result {}

        record Exchanged(long principal, long fee, long paid) implements Result {}

        enum Refused implements Result {
            NOT_BUYABLE, NOT_ENOUGH, GONE, ALREADY_EXCHANGED, PAY_FAILED, UNKNOWN_PRINCIPAL
        }
    }

    private final PawnRules rules;
    /** 이번 기동에서 교환한 현금다발 ID (복제품 거절). */
    private final Set<String> exchanged = new HashSet<>();

    public PawnDesk(PawnRules rules) {
        this.rules = rules;
    }

    public PawnRules rules() {
        return rules;
    }

    public Result sell(Holdings holdings, Payout payout, String item, int amount) {
        Long price = rules.prices().get(item);
        if (price == null || amount < 1) {
            return Result.Refused.NOT_BUYABLE;
        }
        // 총액은 회수 전에 계산한다 (넘침 예외로 아이템만 빠지는 일이 없게, QA P-3)
        long total = Math.multiplyExact(price, (long) amount);
        if (holdings.count(item) < amount || !holdings.take(item, amount)) {
            return Result.Refused.NOT_ENOUGH;
        }
        if (!payout.pay(total)) {
            holdings.restore(item, amount);
            return Result.Refused.PAY_FAILED;
        }
        return new Result.Sold(item, amount, total);
    }

    /**
     * 현금다발 한 개를 교환한다.
     *
     * @param kind      현금다발 종류 아이템 ID
     * @param bundleId  아이템에 기록된 고유 ID
     * @param principal 아이템에 기록된 원금
     */
    public Result exchange(String kind, String bundleId, long principal, Bundle bundle, Payout payout) {
        var cash = rules.cash().get(kind);
        if (cash == null) {
            return Result.Refused.NOT_BUYABLE;
        }
        if (!cash.known(principal)) {
            // 원금표에 없는 값(수정된 아이템 또는 표가 바뀐 뒤의 옛 아이템)은 지급하지 않는다
            return Result.Refused.UNKNOWN_PRINCIPAL;
        }
        if (exchanged.contains(bundleId)) {
            return Result.Refused.ALREADY_EXCHANGED;
        }
        if (!bundle.take()) {
            return Result.Refused.GONE;
        }
        long paid = cash.payout(principal);
        exchanged.add(bundleId);
        if (!payout.pay(paid)) {
            exchanged.remove(bundleId);
            bundle.restore();
            return Result.Refused.PAY_FAILED;
        }
        return new Result.Exchanged(principal, cash.fee(principal), paid);
    }

    /** 이미 교환한 현금다발인지 (화면 표시용). */
    public boolean exchanged(String bundleId) {
        return exchanged.contains(bundleId);
    }
}
