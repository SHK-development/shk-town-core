package kr.shkworld.shktown.core.pawn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * 전당포 규칙 (전당포 시스템 기획서 2026.12.02~03, 상태 확정): 정상 도난품 고정가 매입, 현금다발 원금 추첨·지급률(뒷거래),
 * 절도 보상 아이템 무료 감정(개봉). 수치는 모두 pawnshop.yml에서 온다.
 *
 * @param prices     매입 품목 → 개당 지급액(원)
 * @param cash       현금다발 아이템 ID → 원금표·지급률
 * @param appraisals 개봉 아이템 ID → 내용물 규칙
 */
public record PawnRules(Map<String, Long> prices, Map<String, CashKind> cash, Map<String, Appraisal> appraisals) {
    private static final double EPSILON = 1e-6;

    /** 넣은 순서를 지키는 읽기 전용 사본. null 키·값은 Map.copyOf처럼 거부한다. */
    private static <K, V> Map<K, V> ordered(Map<K, V> source) {
        var copy = new LinkedHashMap<K, V>();
        source.forEach((key, value) -> copy.put(java.util.Objects.requireNonNull(key), java.util.Objects.requireNonNull(value)));
        return java.util.Collections.unmodifiableMap(copy);
    }

    public PawnRules {
        // 판매·감정 화면은 이 순서대로 칸을 채운다. pawnshop.yml에 적은 순서(기획서 표 순서)를 지킨다 (Map.copyOf는 순서를 버린다).
        prices = ordered(prices);
        cash = ordered(cash);
        appraisals = ordered(appraisals);
        prices.forEach((item, price) -> {
            if (price < 1 || price > 100_000_000) {
                throw new IllegalArgumentException("매입가는 1~100,000,000원이어야 합니다: " + item + " = " + price);
            }
        });
        for (var item : prices.keySet()) {
            if (cash.containsKey(item) || appraisals.containsKey(item)) {
                throw new IllegalArgumentException("한 아이템이 판매와 뒷거래·감정에 함께 있을 수 없습니다: " + item);
            }
        }
        for (var item : cash.keySet()) {
            if (appraisals.containsKey(item)) {
                throw new IllegalArgumentException("현금다발은 감정 대상이 될 수 없습니다: " + item);
            }
        }
    }

    /** 확률표 한 줄. {@code item}이 null이면 꽝. */
    public record Weighted<T>(T value, double percent) {
        public Weighted {
            if (!(percent >= 0) || percent > 100) {
                throw new IllegalArgumentException("확률은 0~100%여야 합니다: " + percent);
            }
        }
    }

    /** 합이 100%인 표에서 하나를 뽑는다. */
    static <T> T pick(List<Weighted<T>> table, RandomGenerator random) {
        double roll = random.nextDouble() * 100;
        double sum = 0;
        for (var row : table) {
            sum += row.percent();
            if (roll < sum) {
                return row.value();
            }
        }
        // 부동소수 합이 100보다 아주 조금 작을 때: 마지막 0이 아닌 줄
        for (int i = table.size() - 1; i >= 0; i--) {
            if (table.get(i).percent() > 0) {
                return table.get(i).value();
            }
        }
        throw new IllegalStateException("빈 확률표");
    }

    static void requireHundred(List<? extends Weighted<?>> table, String what) {
        if (table.isEmpty()) {
            throw new IllegalArgumentException(what + ": 표가 비어 있습니다.");
        }
        double sum = table.stream().mapToDouble(Weighted::percent).sum();
        if (Math.abs(sum - 100) > EPSILON) {
            throw new IllegalArgumentException(what + ": 확률 합계가 100%가 아닙니다(" + sum + "%).");
        }
    }

    /**
     * 현금다발 한 종류: 획득할 때 원금을 한 번 정하고, 뒷거래에서 원금의 {@code payoutPercent}%(원 단위 내림)를 지급한다.
     */
    public record CashKind(List<Weighted<Long>> principals, int payoutPercent) {
        public CashKind {
            principals = List.copyOf(principals);
            requireHundred(principals, "현금다발 원금표");
            for (var row : principals) {
                if (row.value() == null || row.value() < 1 || row.value() > 100_000_000) {
                    throw new IllegalArgumentException("원금은 1~100,000,000원이어야 합니다: " + row.value());
                }
            }
            if (payoutPercent < 1 || payoutPercent > 100) {
                throw new IllegalArgumentException("지급률은 1~100%여야 합니다: " + payoutPercent);
            }
        }

        public long roll(RandomGenerator random) {
            return pick(principals, random);
        }

        public long payout(long principal) {
            return principal * payoutPercent / 100;
        }

        public long fee(long principal) {
            return principal - payout(principal);
        }

        public boolean known(long principal) {
            return principals.stream().anyMatch(row -> row.value() == principal);
        }
    }

    /** 독립 판정 구성품: {@code rolls}번 각각 {@code percent}% 확률로 {@code amount}개. */
    public record Independent(String item, double percent, int rolls, int amount) {
        public Independent {
            if (item == null || item.isBlank() || !(percent >= 0) || percent > 100 || rolls < 1 || rolls > 64
                    || amount < 1 || amount > 64) {
                throw new IllegalArgumentException("독립 판정 구성품이 올바르지 않습니다: " + item);
            }
        }
    }

    /** 추첨표 한 줄의 당첨물: {@code item}을 {@code amount}개. */
    public record Prize(String item, int amount) {
        public Prize {
            if (item == null || item.isBlank() || amount < 1 || amount > 64) {
                throw new IllegalArgumentException("추첨 당첨물이 올바르지 않습니다: " + item);
            }
        }
    }

    /**
     * 개봉 규칙. 독립 판정 구성품(비닐봉지)과 합 100% 추첨표를 {@code draws}번 뽑는 방식(소형·중형 도난품)을 함께 쓸 수 있다.
     * 추첨표의 {@code value}가 null인 줄은 꽝이다.
     */
    public record Appraisal(List<Independent> independent, int draws, List<Weighted<Prize>> table) {
        public Appraisal {
            independent = List.copyOf(independent);
            table = table == null ? List.of() : List.copyOf(new ArrayList<>(table));
            if (draws < 0 || draws > 16) {
                throw new IllegalArgumentException("추첨 횟수는 0~16이어야 합니다: " + draws);
            }
            if (draws > 0) {
                requireHundred(table, "감정 추첨표");
            } else if (!table.isEmpty()) {
                throw new IllegalArgumentException("추첨표가 있으면 추첨 횟수가 1 이상이어야 합니다.");
            }
            if (independent.isEmpty() && draws == 0) {
                throw new IllegalArgumentException("내용물이 없는 개봉 규칙입니다.");
            }
        }

        /** 결과를 아이템별 개수로 돌려준다 (순서 유지). 비어 있으면 아무것도 얻지 못함. */
        public Map<String, Integer> roll(RandomGenerator random) {
            var result = new LinkedHashMap<String, Integer>();
            for (var part : independent) {
                for (int i = 0; i < part.rolls(); i++) {
                    if (random.nextDouble() * 100 < part.percent()) {
                        result.merge(part.item(), part.amount(), Integer::sum);
                    }
                }
            }
            for (int i = 0; i < draws; i++) {
                var prize = pick(table, random);
                if (prize != null) {
                    result.merge(prize.item(), prize.amount(), Integer::sum);
                }
            }
            return result;
        }

        /** 한 번 개봉에 나올 수 있는 아이템 종류 수의 상한 (인벤토리 빈 칸 확인용). */
        public int maxKinds() {
            return independent.size() + draws;
        }

        /** 내용물로 나올 수 있는 모든 아이템 ID (아이템 정의 확인용). */
        public List<String> items() {
            var items = new ArrayList<String>();
            independent.forEach(part -> items.add(part.item()));
            table.stream().map(Weighted::value).filter(java.util.Objects::nonNull).forEach(prize -> items.add(prize.item()));
            return items;
        }
    }
}
