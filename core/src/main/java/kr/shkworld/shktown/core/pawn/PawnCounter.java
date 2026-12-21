package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnDesk.Result;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 전당포 창구: 상자 화면과 {@code /전당포} 명령이 함께 쓰는 판매·교환 한 길. 서버 상태 확인과 현금다발 찾기를 맡고,
 * 돈과 아이템의 순서는 {@link PawnDesk}가 지킨다. 서버 메인 스레드에서만 부른다.
 *
 * <p>교환은 <b>다발 고유 ID</b>로만 한다. 화면이 칸 번호나 원금을 보내도 믿지 않고, 지금 그 플레이어의 가방에서 그 ID를 가진
 * 다발을 찾아 종류·원금을 아이템에 기록된 값으로 다시 읽는다. 없으면(없는 ID, 다른 사람의 다발, 이미 교환해 사라진 다발)
 * 아무것도 하지 않고 {@link Result.Refused#GONE}을 돌려준다. 같은 ID의 복제품이 남아 있으면 {@link PawnDesk}가 거절한다.
 */
public final class PawnCounter {
    public enum Status { OPEN, DISABLED, DRAINING }

    /** 가방에서 찾은 현금다발: 아이템에 기록된 종류와 원금, 그리고 회수 수단. */
    public record Found(String kind, long principal, PawnDesk.Bundle bundle) {}

    /** 한 플레이어의 가방에서 현금다발을 찾는다. 고유 ID와 원금이 기록되지 않은 다발은 없는 것으로 본다. */
    public interface Bundles {
        Optional<Found> find(String bundleId);
    }

    private final PawnDesk desk;
    private final Supplier<Status> status;
    private final BooleanSupplier exchangeReady;
    private final Predicate<String> available;

    /**
     * @param status        지금 거래를 받는가 (설정 꺼짐, 안전 종료 중)
     * @param exchangeReady 교환 기록(DB)을 읽어 둬서 복제품을 걸러낼 수 있는가
     * @param available     아이템 정의가 있는 아이템인가 (CraftEngine에 없으면 판매하지 않는다)
     */
    public PawnCounter(PawnDesk desk, Supplier<Status> status, BooleanSupplier exchangeReady, Predicate<String> available) {
        this.desk = desk;
        this.status = status;
        this.exchangeReady = exchangeReady;
        this.available = available;
    }

    public PawnDesk desk() {
        return desk;
    }

    public Status status() {
        return status.get();
    }

    public boolean open() {
        return status() == Status.OPEN;
    }

    private Result.Refused closed() {
        return switch (status()) {
            case OPEN -> null;
            case DISABLED -> Result.Refused.DISABLED;
            case DRAINING -> Result.Refused.DRAINING;
        };
    }

    /** @param item 전체 아이템 ID (네임스페이스 포함) */
    public Result sell(PawnDesk.Holdings holdings, PawnDesk.Payout payout, String item, int amount) {
        var refused = closed();
        if (refused != null) {
            return refused;
        }
        if (!available.test(item)) {
            return Result.Refused.NOT_BUYABLE;
        }
        return desk.sell(holdings, payout, item, amount);
    }

    public Result exchange(Bundles bundles, PawnDesk.Payout payout, String bundleId) {
        var refused = closed();
        if (refused != null) {
            return refused;
        }
        if (!exchangeReady.getAsBoolean()) {
            return Result.Refused.UNAVAILABLE;
        }
        var found = bundles.find(bundleId);
        if (found.isEmpty()) {
            return Result.Refused.GONE;
        }
        var bundle = found.get();
        return desk.exchange(bundle.kind(), bundleId, bundle.principal(), bundle.bundle(), payout);
    }
}
