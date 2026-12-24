package kr.shkworld.shktown.core.bank;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 송금 한도와 수수료 (bank.md BANK-REQ-002·004). 값은 설정에서 오는 임시값이다 (BANK-OPEN-001).
 * 금액은 원 단위 정수다.
 *
 * @param maxOnce    1회 최대 송금액
 * @param maxDay     하루(Asia/Seoul) 보낸 합계 최대 (진행 중 포함)
 * @param feePercent 수수료율(%). 0이면 수수료 없음
 * @param feeMin     수수료 최소 (수수료율이 0보다 클 때만)
 * @param feeMax     수수료 최대 (0이면 상한 없음)
 */
public record TransferRules(long maxOnce, long maxDay, BigDecimal feePercent, long feeMin, long feeMax) {
    private static final Pattern AMOUNT = Pattern.compile("\\p{Nd}+|\\p{Nd}{1,3}([, ]\\p{Nd}{3})+");

    public enum Refusal { NOT_POSITIVE, OVER_ONCE, OVER_DAY }

    public TransferRules {
        if (maxOnce < 1 || maxDay < maxOnce) {
            throw new IllegalArgumentException("송금 한도는 1 이상이고 1일 한도는 1회 한도 이상이어야 합니다.");
        }
        if (feePercent == null || feePercent.signum() < 0 || feePercent.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("수수료율은 0~100%여야 합니다.");
        }
        if (feeMin < 0 || feeMax < 0 || (feeMax > 0 && feeMax < feeMin)) {
            throw new IllegalArgumentException("수수료 최소·최대가 올바르지 않습니다.");
        }
    }

    /** 수수료: 금액 × 수수료율, 원 미만 버림, 최소·최대 적용. 수수료율이 0이면 0. */
    public long fee(long amount) {
        if (feePercent.signum() == 0) {
            return 0;
        }
        long fee = BigDecimal.valueOf(amount).multiply(feePercent)
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).longValueExact();
        fee = Math.max(fee, feeMin);
        return feeMax > 0 ? Math.min(fee, feeMax) : fee;
    }

    /** @param sentToday 오늘 이미 보낸 합계 (진행 중 포함, 수수료 제외) */
    public Optional<Refusal> check(long amount, long sentToday) {
        if (amount <= 0) {
            return Optional.of(Refusal.NOT_POSITIVE);
        }
        if (amount > maxOnce) {
            return Optional.of(Refusal.OVER_ONCE);
        }
        if (sentToday > maxDay - amount) {
            return Optional.of(Refusal.OVER_DAY);
        }
        return Optional.empty();
    }

    /**
     * "1,000" "1000" "1 000" "1000원" "1000 원" 같은 입력. 숫자가 아니거나 소수·음수 기호가 있으면 비어 있다.
     * 쉼표와 띄어쓰기는 세 자리마다 있을 때만 받는다. "1 50"처럼 뜻이 분명하지 않은 것을 붙여 읽으면 다른 금액이 되기 때문이다.
     */
    public static Optional<Long> parseAmount(String text) {
        if (text == null) {
            return Optional.empty();
        }
        var number = text.strip();
        if (number.endsWith("원")) {
            number = number.substring(0, number.length() - 1).strip();
        }
        if (!AMOUNT.matcher(number).matches()) {
            return Optional.empty();
        }
        var digits = number.replaceAll("[, ]", "");
        if (digits.length() > 15) {
            return Optional.empty();
        }
        return Optional.of(Long.parseLong(digits));
    }
}
