package kr.shkworld.shktown.core.market;

import java.util.Collection;
import java.util.Optional;

/**
 * 상점 보호 기능 자체의 상태 (market.md MARKET-DEC-007, 개발자 결정 2026-12-08).
 *
 * <ul>
 *   <li>{@code NOT_REQUIRED}: UltimateShop이 없다. 보호할 상점이 없으므로 운영에 제약 없음.</li>
 *   <li>{@code ACTIVE}: 보호 리스너가 동작한다. 거래 이상은 차단기가 <b>상점 거래만</b> 막는다(B-2).</li>
 *   <li>{@code FAILED}: 보호를 켜지 못했거나 운영 중 꺼졌다. <b>일반 플레이어 접속을 거부하고 이미 접속한 일반
 *       플레이어도 내보낸다.</b> {@code shktown.market.bypass}는 점검용 접속만 허용하며 차단기를 우회하지 않는다.
 *       한 번 FAILED가 되면 재시작 전까지 돌아오지 않는다(관리자 명령으로도 재개 불가).</li>
 * </ul>
 */
public final class MarketProtection {
    public enum Status { NOT_REQUIRED, ACTIVE, FAILED }

    private volatile Status status;
    private volatile String failure;

    private MarketProtection(Status status, String failure) {
        this.status = status;
        this.failure = failure;
    }

    public static MarketProtection notRequired() {
        return new MarketProtection(Status.NOT_REQUIRED, null);
    }

    public static MarketProtection active() {
        return new MarketProtection(Status.ACTIVE, null);
    }

    public static MarketProtection failed(String reason) {
        return new MarketProtection(Status.FAILED, reason);
    }

    public Status status() {
        return status;
    }

    public String failure() {
        return failure;
    }

    /** 운영 중 보호가 꺼졌음을 기록한다. 되돌릴 수 없다. 처음 FAILED가 될 때만 true. */
    public synchronized boolean fail(String reason) {
        if (status == Status.FAILED) {
            return false;
        }
        status = Status.FAILED;
        failure = reason;
        return true;
    }

    public boolean healthy() {
        return status != Status.FAILED;
    }

    /** 상점 거래를 검사할 수 있는 상태인가. ACTIVE가 아니면 거래를 모두 취소한다. */
    public boolean guarding() {
        return status == Status.ACTIVE;
    }

    /**
     * 거래 리스너를 등록해야 하는가. UltimateShop이 있으면 보호가 FAILED여도 등록한다: FAILED에서는 리스너가 모든 거래를
     * 취소한다 ({@link #guarding()} false). 등록하지 않으면 bypass 계정의 거래가 검사 없이 진행된다 (S8 G8에서 발견).
     */
    public boolean needsGuard() {
        return status != Status.NOT_REQUIRED;
    }

    /** 이 플레이어가 서버에 머물 수 있는가 (접속 시·운영 중 모두). */
    public boolean admits(boolean bypass) {
        return status != Status.FAILED || bypass;
    }

    /**
     * 시작 시 점검: 보호를 켤 수 없는 이유. UltimateShop이 있을 때만 부른다.
     *
     * @param verified 거래 동작을 확인한 버전. 설치된 버전이 정확히 들어 있어야 한다.
     */
    public static Optional<String> startupProblem(String version, Collection<String> verified, boolean vaultEconomy) {
        if (version == null || !verified.contains(version)) {
            return Optional.of("UltimateShop 버전 " + version + "은 확인된 버전이 아닙니다 (확인된 버전: "
                    + String.join(", ", verified) + ")");
        }
        if (!vaultEconomy) {
            return Optional.of("Vault 경제 서비스가 없어 거래 잔액을 확인할 수 없습니다");
        }
        return Optional.empty();
    }

    /** 운영 중 점검: 보호가 꺼진 이유. */
    public static Optional<String> runtimeProblem(boolean shopInstalled, boolean sameShopInstance,
                                                  boolean listenersRegistered) {
        if (shopInstalled && !sameShopInstance) {
            return Optional.of("UltimateShop이 다시 로드되었거나 새로 설치되었습니다 (보호 리스너가 새 인스턴스에 연결되지 않음)");
        }
        if (!listenersRegistered) {
            return Optional.of("상점 보호 리스너 등록이 해제되었습니다");
        }
        return Optional.empty();
    }
}
