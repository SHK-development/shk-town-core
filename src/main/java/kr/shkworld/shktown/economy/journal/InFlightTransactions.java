package kr.shkworld.shktown.economy.journal;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 이 서버 프로세스에서 외부 작업(출금 등)이 진행 중일 수 있는 거래 목록 (economy.md 8.7 공통 보호 장치).
 *
 * <p>정상 흐름은 의도 기록(T1) <b>전에</b> 등록하고 결과 기록(③)이 끝난 <b>후에만</b> 해제한다. 자동 점검과
 * 관리자 해소는 등록된 거래를 건드리지 않는다. "오래됨"은 거래가 끝났다는 증거가 아니기 때문이다.
 *
 * <p>근거와 전제: MeowEco는 같은 JVM에서 동기 호출되므로 등록되지 않은 거래는 출금 호출이 이미 끝났거나, 이전
 * 프로세스와 함께 끝났다. <b>Core DB를 쓰는 서버 프로세스가 하나</b>일 때만 성립한다 (ECONOMY-RISK-017).
 * 해제되지 않으면 그 거래는 재시작 전까지 자동·관리자 처리에서 제외된다 (안전 쪽 실패).
 */
public final class InFlightTransactions {
    private final Set<UUID> active = ConcurrentHashMap.newKeySet();

    public void register(UUID txId) {
        if (!active.add(txId)) {
            throw new IllegalStateException("이미 진행 중으로 등록된 거래입니다: " + txId);
        }
    }

    public void release(UUID txId) {
        active.remove(txId);
    }

    public boolean contains(UUID txId) {
        return active.contains(txId);
    }

    /** 현재 등록된 거래 ID (복사본). 안전 종료 대기 조건과 기록에 쓴다. */
    public Set<UUID> ids() {
        return Set.copyOf(active);
    }
}
