package kr.shkworld.shktown.economy.journal;

import java.util.Map;
import java.util.Objects;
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
 *
 * <p>각 거래의 처리 단계({@link Progress})도 함께 둔다. 종료 시 미완료 거래를 기록할 때 쓴다 (S9 H1, operations.md).
 */
public final class InFlightTransactions {
    /** 처리 단계. 순서대로 진행한다. */
    public enum Stage {
        /** ① 의도 기록 중 (거래 행이 아직 없을 수 있음). */
        RECORDING_INTENT,
        /** ① 출금 호출 중. */
        DEBITING,
        /** ① 출금 결과를 받음, ② 대기. */
        DEBIT_RETURNED,
        /** ② 재료 차감·저장 중 (메인 스레드). */
        SETTLING,
        /** ② 끝남, ③ 대기. */
        SETTLED,
        /** ③ 결과 기록 중. */
        RECORDING_RESULT
    }

    /** 재료 상태. 재료는 메인 스레드의 ②에서만 바뀐다. */
    public enum Materials {
        /** 차감을 시작하지 않았다. */
        UNTOUCHED,
        /** 차감과 저장을 마쳤다. */
        TAKEN,
        /** 차감을 시작했으나 결과가 불확실하다 (차감·저장 실패 또는 ② 도중). */
        UNCERTAIN
    }

    /** @param detail 출금 결과·정산 종류 등 사람이 읽는 설명 (판단에 쓰지 않음) */
    public record Progress(Stage stage, Materials materials, String detail) {
        public Progress {
            Objects.requireNonNull(stage, "stage");
            Objects.requireNonNull(materials, "materials");
            detail = detail == null ? "" : detail;
        }
    }

    private final Map<UUID, Progress> active = new ConcurrentHashMap<>();

    public void register(UUID txId) {
        if (active.putIfAbsent(txId, new Progress(Stage.RECORDING_INTENT, Materials.UNTOUCHED, null)) != null) {
            throw new IllegalStateException("이미 진행 중으로 등록된 거래입니다: " + txId);
        }
    }

    /** 등록된 거래의 단계를 바꾼다. 이미 해제된 거래는 다시 등록하지 않는다. */
    public void advance(UUID txId, Stage stage, Materials materials, String detail) {
        active.computeIfPresent(txId, (id, previous) -> new Progress(stage, materials, detail));
    }

    public void release(UUID txId) {
        active.remove(txId);
    }

    public boolean contains(UUID txId) {
        return active.containsKey(txId);
    }

    /** 현재 등록된 거래 ID (복사본). */
    public Set<UUID> ids() {
        return Set.copyOf(active.keySet());
    }

    /** 현재 등록된 거래와 단계 (복사본). */
    public Map<UUID, Progress> snapshot() {
        return Map.copyOf(active);
    }
}
