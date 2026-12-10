package kr.shkworld.shktown.core.storage;

import java.math.BigDecimal;
import java.util.List;

/**
 * 창고 해금·확장 가격. 1열(9칸)은 게임머니, 2열부터는 크레딧(CD). 열 수 상한은 6(54칸)이다.
 *
 * @param expansionCredits 2~6열 가격 (순서대로 5개)
 */
public record StoragePrices(BigDecimal firstRow, List<Long> expansionCredits) {
    public static final int MAX_ROWS = 6;

    public StoragePrices {
        expansionCredits = List.copyOf(expansionCredits);
        if (firstRow.signum() <= 0 || expansionCredits.size() != MAX_ROWS - 1
                || expansionCredits.stream().anyMatch(price -> price <= 0)) {
            throw new IllegalArgumentException("창고 가격은 1열 게임머니와 2~6열 크레딧 5개가 모두 0보다 커야 합니다.");
        }
    }

    /** 현재 rows(1~5)에서 다음 열을 여는 크레딧 가격. */
    public long creditsForNext(int rows) {
        if (rows < 1 || rows >= MAX_ROWS) {
            throw new IllegalArgumentException("크레딧 확장 대상이 아닙니다: " + rows);
        }
        return expansionCredits.get(rows - 1);
    }
}
