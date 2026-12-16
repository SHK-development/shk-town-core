package kr.shkworld.shktown.core.credit;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;

/**
 * 크레딧 카드: 아이템 ID → 사용하면 받는 CD (「경제/크레딧」 기획서 표, T-CORE-031). config.yml {@code credit.cards}.
 */
public record CreditCards(Map<String, Long> amounts) {
    /** 한 번에 지급할 수 있는 최대 CD (운영진 지급 상한과 같다). */
    public static final long MAX_AMOUNT = 1_000_000_000L;

    public CreditCards {
        for (var entry : amounts.entrySet()) {
            if (entry.getKey() == null || !entry.getKey().contains(":")) {
                throw new IllegalArgumentException("크레딧 카드 ID는 네임스페이스를 포함해야 합니다: " + entry.getKey());
            }
            if (entry.getValue() == null || entry.getValue() <= 0 || entry.getValue() > MAX_AMOUNT) {
                throw new IllegalArgumentException("크레딧 카드 " + entry.getKey() + "의 CD는 1~" + MAX_AMOUNT + "이어야 합니다: "
                        + entry.getValue());
            }
        }
        amounts = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(amounts));
    }

    public OptionalLong amount(String itemId) {
        var value = amounts.get(itemId);
        return value == null ? OptionalLong.empty() : OptionalLong.of(value);
    }
}
