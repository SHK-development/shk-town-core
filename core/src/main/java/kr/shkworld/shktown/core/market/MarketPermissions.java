package kr.shkworld.shktown.core.market;

/** 상점 보호 권한 노드 (plugin.yml과 일치, 기본값 false). */
public final class MarketPermissions {
    /** 차단기 상태 조회, 차단·보호 이상 알림 */
    public static final String INSPECT = "shktown.market.inspect";
    /** 차단기 해제·수동 차단 */
    public static final String RESET = "shktown.market.reset";
    /** 보호 기능 비정상일 때 점검용 접속만 허용. 상점 거래 차단은 우회하지 않는다 */
    public static final String BYPASS = "shktown.market.bypass";

    private MarketPermissions() {}
}
