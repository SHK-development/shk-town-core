package kr.shkworld.shktown.core.medical;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 일반 치료의 제안·진행 상태 (의료대원 기획서 자, docs/specs/public/medical.md MEDICAL-REQ-010). 돈과 체력은 다루지 않는다.
 * 스레드 안전하지 않다 (메인 스레드 전용).
 *
 * <ul>
 *   <li>환자 한 명에게 열린 제안은 하나다. 새 제안은 이전 제안을 대신한다. 제안은 {@code offerMillis} 동안 유효하다.</li>
 *   <li>수락하면 제안을 꺼내 "결제 중"으로 묶고, 결제가 끝나면 치료가 시작된다.</li>
 *   <li>구급대원 한 명과 환자 한 명은 동시에 치료 하나에만 들어간다 (결제 중 포함).</li>
 * </ul>
 */
public final class Treatments {
    public record Offer(UUID medic, UUID target, long createdAt) {
        public Offer {
            Objects.requireNonNull(medic, "medic");
            Objects.requireNonNull(target, "target");
        }
    }

    /** 진행 중인 치료. split은 수락 때 정한 치료비와 분배다. */
    public record Treatment(UUID medic, UUID target, MedicalFees.Split split, long startedAt) {}

    /** {@code ALREADY_OFFERED}: 같은 구급대원이 같은 환자에게 낸 제안이 아직 유효하다 (우클릭 유지로 다시 보내지 않는다). */
    public enum Offered { OFFERED, ALREADY_OFFERED, MEDIC_BUSY, TARGET_BUSY }

    private long offerMillis;
    private final Map<UUID, Offer> offers = new HashMap<>();
    /** 수락해서 결제 중인 제안 (환자 → 제안). */
    private final Map<UUID, Offer> paying = new HashMap<>();
    private final Map<UUID, Treatment> byMedic = new HashMap<>();
    private final Map<UUID, Treatment> byTarget = new HashMap<>();

    public Treatments(long offerMillis) {
        offerMillis(offerMillis);
    }

    /** 제안 유효 시간을 바꾼다. 열려 있는 제안에도 새 시간이 적용된다. */
    public void offerMillis(long offerMillis) {
        if (offerMillis <= 0) {
            throw new IllegalArgumentException("제안 유효 시간은 양수입니다: " + offerMillis);
        }
        this.offerMillis = offerMillis;
    }

    public long offerMillis() {
        return offerMillis;
    }

    public Offered offer(UUID medic, UUID target, long now) {
        if (busy(medic)) {
            return Offered.MEDIC_BUSY;
        }
        if (busy(target)) {
            return Offered.TARGET_BUSY;
        }
        if (offerFor(target, now).filter(offer -> offer.medic().equals(medic)).isPresent()) {
            return Offered.ALREADY_OFFERED;
        }
        offers.put(target, new Offer(medic, target, now));
        return Offered.OFFERED;
    }

    /** 환자에게 열린 유효한 제안. */
    public Optional<Offer> offerFor(UUID target, long now) {
        var offer = offers.get(target);
        return offer == null || expired(offer, now) ? Optional.empty() : Optional.of(offer);
    }

    /** 수락: 유효한 제안을 꺼내 결제 중으로 둔다. 제안이 없거나 그사이 구급대원이 다른 치료에 들어갔으면 빈 값. */
    public Optional<Offer> accept(UUID target, long now) {
        var offer = offerFor(target, now);
        if (offer.isEmpty() || busy(offer.get().medic())) {
            return Optional.empty();
        }
        offers.remove(target);
        paying.put(target, offer.get());
        return offer;
    }

    /** 거절·취소: 열린 제안을 지운다. */
    public Optional<Offer> withdraw(UUID target) {
        return Optional.ofNullable(offers.remove(target));
    }

    /** 결제가 끝나 치료를 시작한다. 결제 중이 아니면 예외. */
    public Treatment start(UUID target, MedicalFees.Split split, long now) {
        var offer = paying.remove(target);
        if (offer == null) {
            throw new IllegalStateException("결제 중인 치료가 아닙니다: " + target);
        }
        var treatment = new Treatment(offer.medic(), target, split, now);
        byMedic.put(offer.medic(), treatment);
        byTarget.put(target, treatment);
        return treatment;
    }

    /** 결제가 실패했거나 결제 뒤 시작할 수 없게 됐다. */
    public void abandon(UUID target) {
        paying.remove(target);
    }

    /** 치료를 끝낸다(완료·취소). medic 또는 target 어느 쪽 ID든 받는다. */
    public Optional<Treatment> end(UUID player) {
        var treatment = byMedic.containsKey(player) ? byMedic.get(player) : byTarget.get(player);
        if (treatment == null) {
            return Optional.empty();
        }
        byMedic.remove(treatment.medic());
        byTarget.remove(treatment.target());
        return Optional.of(treatment);
    }

    public Optional<Treatment> treatment(UUID player) {
        return Optional.ofNullable(byMedic.containsKey(player) ? byMedic.get(player) : byTarget.get(player));
    }

    public Optional<Treatment> treatmentOf(UUID target) {
        return Optional.ofNullable(byTarget.get(target));
    }

    public List<Treatment> treatments() {
        return List.copyOf(byMedic.values());
    }

    /** 유효 시간이 지난 제안을 지우고 돌려준다. */
    public List<Offer> expire(long now) {
        var expired = new ArrayList<Offer>();
        offers.values().removeIf(offer -> {
            if (expired(offer, now)) {
                expired.add(offer);
                return true;
            }
            return false;
        });
        return expired;
    }

    /** 이 플레이어가 낸 제안·받은 제안을 모두 지운다 (접속 종료 등). */
    public List<Offer> forget(UUID player) {
        var removed = new ArrayList<Offer>();
        offers.values().removeIf(offer -> {
            if (offer.medic().equals(player) || offer.target().equals(player)) {
                removed.add(offer);
                return true;
            }
            return false;
        });
        return removed;
    }

    /** 결제 중이거나 치료 중인가 (구급대원·환자 어느 쪽이든). */
    public boolean busy(UUID player) {
        return byMedic.containsKey(player) || byTarget.containsKey(player) || paying.containsKey(player)
                || paying.values().stream().anyMatch(offer -> offer.medic().equals(player));
    }

    private boolean expired(Offer offer, long now) {
        return now - offer.createdAt() >= offerMillis;
    }
}
