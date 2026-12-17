package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.core.medical.EmergencyCalls.Call;
import kr.shkworld.shktown.core.medical.MedicalFees.Split;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * 119 응급구조 비용의 돈 처리 (medical.md MEDICAL-REQ-001·002·006~008·011). 선결제는 구조가 끝날 때까지 보관했다가
 * 구조 성공이면 구급대원 몫·중앙 국고로 나누고, 그 밖의 종료는 실제로 낸 사람에게 전액 돌려준다.
 *
 * <p>구현은 경제 거래 기록(영수증 출금·영수증 환불)을 쓴다. 영수증 환불은 ⑰ 체인(송금)에 있어, 그것이 main에 들어오기
 * 전에는 {@link #UNAVAILABLE}로 두고 신고를 받지 않는다. 결과 콜백은 메인 스레드에서 부른다.
 */
public interface RescuePayments {
    /** 선결제 결과. 성공이면 실제로 낸 사람. */
    sealed interface Prepaid {
        record Paid(UUID payer) implements Prepaid {}

        /** 대상·신고자 모두 돈이 부족하다. */
        record Insufficient() implements Prepaid {}

        /** 결제 기능이 없거나 실패했다(출금 여부 불명 포함). 신고를 열지 않는다. */
        record Failed(String reason) implements Prepaid {}
    }

    /** 이 기능을 쓸 수 있는가. false면 신고를 받지 않는다. */
    boolean available();

    /** 대상이 먼저, 부족하면 신고자가 낸다 (사.②). 대상 본인 신고면 target == reporter. */
    void prepay(UUID target, UUID reporter, long fee, Consumer<Prepaid> done);

    /** 보관한 선결제를 낸 사람에게 전액 돌려준다. */
    void refund(Call call);

    /** 구조 성공: 보관한 선결제를 구급대원 몫과 중앙 국고로 나눈다. */
    void settle(Call call, UUID medic, Split split);

    RescuePayments UNAVAILABLE = new RescuePayments() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public void prepay(UUID target, UUID reporter, long fee, Consumer<Prepaid> done) {
            done.accept(new Prepaid.Failed("unavailable"));
        }

        @Override
        public void refund(Call call) {
            throw new IllegalStateException("결제 기능이 없어 선결제가 있을 수 없습니다: " + call);
        }

        @Override
        public void settle(Call call, UUID medic, Split split) {
            throw new IllegalStateException("결제 기능이 없어 선결제가 있을 수 없습니다: " + call);
        }
    };
}
