package kr.shkworld.shktown.core.pawn;

import java.util.HashSet;
import java.util.Set;

/**
 * 전당포 거래 순서 (아이템 → 돈). 모든 호출은 같은 스레드(서버 메인 스레드)에서 한다.
 *
 * <p>순서는 <b>입금 → 회수</b>다 (개발자 결정 D-005 F, POLICIES-POL-078 계열: 아이템 증발 금지). 확인 → 지급 → 회수 순서로
 * 하고, 지급이 실패하면 아무것도 회수하지 않는다. 같은 틱이라 확인과 회수 사이에 아이템이 사라질 수 없지만, 회수가 실패하면
 * 지급을 되돌린다. 크래시 때 남는 창은 "입금 커밋 ~ 가방 저장" 사이의 복제(ms)뿐이고 손실은 없다.
 * 같은 현금다발(고유 ID)은 한 번만 교환한다: 복제된 현금다발은 거절하고 아이템을 건드리지 않는다.
 */
public final class PawnDesk {
    /** 플레이어 소지품. */
    public interface Holdings {
        int count(String item);

        /** 정확히 {@code amount}개를 회수하면 true, 모자라면 아무것도 회수하지 않고 false. */
        boolean take(String item, int amount);
    }

    /** 특정 현금다발 한 개. */
    public interface Bundle {
        /** 그 현금다발이 아직 소지품의 그 자리에 있는가. */
        boolean present();

        /** 그 현금다발이 아직 있으면 회수하고 true. */
        boolean take();
    }

    /** 단일 지급 경로 (재원: 발행, 개발자 답변 15). */
    public interface Payout {
        boolean pay(long amount);

        /** 지급 뒤 회수에 실패했을 때 지급을 되돌린다. */
        void refund(long amount);
    }

    public sealed interface Result {
        record Sold(String item, int amount, long total) implements Result {}

        record Exchanged(long principal, long fee, long paid) implements Result {}

        enum Refused implements Result {
            NOT_BUYABLE, NOT_ENOUGH, GONE, ALREADY_EXCHANGED, PAY_FAILED, UNKNOWN_PRINCIPAL,
            /** 아래 셋은 {@link PawnCounter}가 거래 전에 돌려준다: 꺼짐 / 안전 종료 중 / 교환 기록을 쓸 수 없음. */
            DISABLED, DRAINING, UNAVAILABLE
        }
    }

    private PawnRules rules;
    /** 이번 기동에서 교환한 현금다발 ID (복제품 거절). */
    private final Set<String> exchanged = new HashSet<>();

    public PawnDesk(PawnRules rules) {
        this.rules = rules;
    }

    public PawnRules rules() {
        return rules;
    }

    /** 다시 읽은 가격·원금표로 바꾼다. 교환한 현금다발 기록은 그대로다. */
    public void rules(PawnRules rules) {
        this.rules = rules;
    }

    public Result sell(Holdings holdings, Payout payout, String item, int amount) {
        Long price = rules.prices().get(item);
        if (price == null || amount < 1) {
            return Result.Refused.NOT_BUYABLE;
        }
        // 총액은 먼저 계산한다 (넘침 예외가 거래 중간에 나지 않게, QA P-3)
        long total = Math.multiplyExact(price, (long) amount);
        if (holdings.count(item) < amount) {
            return Result.Refused.NOT_ENOUGH;
        }
        if (!payout.pay(total)) {
            return Result.Refused.PAY_FAILED;
        }
        if (!holdings.take(item, amount)) {
            payout.refund(total);
            return Result.Refused.NOT_ENOUGH;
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
        if (!bundle.present()) {
            return Result.Refused.GONE;
        }
        long paid = cash.payout(principal);
        exchanged.add(bundleId);
        if (!payout.pay(paid)) {
            exchanged.remove(bundleId);
            return Result.Refused.PAY_FAILED;
        }
        if (!bundle.take()) {
            payout.refund(paid);
            exchanged.remove(bundleId);
            return Result.Refused.GONE;
        }
        return new Result.Exchanged(principal, cash.fee(principal), paid);
    }

    /** DB에 남은 교환 기록을 반영한다 (기동 때). */
    public void markExchanged(java.util.Collection<String> bundleIds) {
        exchanged.addAll(bundleIds);
    }

    /** 이미 교환한 현금다발인지 (화면 표시용). */
    public boolean exchanged(String bundleId) {
        return exchanged.contains(bundleId);
    }
}
