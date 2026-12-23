package kr.shkworld.shktown.core.pawn;

import kr.shkworld.shktown.core.pawn.PawnRules.Appraisal;

import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * 감정 규칙 (전당포 시스템 기획서 12-18판 확정, 감정 라이센스 기획서 12-18판 검토 중). 비닐봉지·소형·중형 도난품을 열기 전에
 * 감정 성공 여부를 한 번 판정한다. 성공하면 대상·돋보기를 1개씩 쓰고 {@link Appraisal} 보상표를 적용한다. 실패하면 보상 없이
 * 대상과 돋보기의 파괴 여부를 따로 판정한다. 대리 감정(전당포)은 보너스 없이 기본 확률만, 직접 감정(감정 라이센스)은 등급
 * 보너스를 더한다. 수치는 모두 pawnshop.yml {@code appraisal}에서 온다.
 *
 * @param magnifierItem 감정용 돋보기 아이템 ID (건당 1개)
 * @param proxyFee      대리 감정료(원). 국고 몫은 config.yml {@code treasury.revenue-percent.PAWN_APPRAISAL}
 * @param seconds       [감정하기]부터 판정까지 걸리는 시간(초)
 * @param failureXp     직접 감정 실패 경험치 (대상·파괴 결과와 무관)
 * @param shop          전당포 돋보기 판매 묶음
 * @param odds          감정 대상 아이템 ID → 확률·경험치. 키는 보상표({@link PawnRules#appraisals})와 같아야 한다
 */
public record AppraisalRules(String magnifierItem, long proxyFee, double seconds, int failureXp, Bundle shop,
                             Map<String, Odds> odds) {
    public AppraisalRules {
        Objects.requireNonNull(magnifierItem, "magnifierItem");
        Objects.requireNonNull(shop, "shop");
        if (proxyFee < 1 || proxyFee > 100_000_000) {
            throw new IllegalArgumentException("대리 감정료는 1~100,000,000원이어야 합니다: " + proxyFee);
        }
        if (!(seconds > 0) || seconds > 60) {
            throw new IllegalArgumentException("감정 시간은 0초 초과 60초 이하여야 합니다: " + seconds);
        }
        if (failureXp < 0) {
            throw new IllegalArgumentException("실패 경험치는 0 이상이어야 합니다: " + failureXp);
        }
        var copy = new LinkedHashMap<String, Odds>();
        odds.forEach((item, value) -> copy.put(Objects.requireNonNull(item), Objects.requireNonNull(value)));
        odds = Collections.unmodifiableMap(copy);
    }

    /** 감정 대상 하나의 확률(%)과 직접 감정 성공 경험치. */
    public record Odds(double success, double destroyTarget, double destroyMagnifier, int successXp) {
        public Odds {
            for (double percent : new double[]{success, destroyTarget, destroyMagnifier}) {
                if (!(percent >= 0) || percent > 100) {
                    throw new IllegalArgumentException("확률은 0~100%여야 합니다: " + percent);
                }
            }
            if (successXp < 0) {
                throw new IllegalArgumentException("성공 경험치는 0 이상이어야 합니다: " + successXp);
            }
        }

        /** 보너스(%p)를 더한 성공률. 0~100%로 자른다. 대리 감정은 보너스 0으로 부른다. */
        public double success(double bonus) {
            return Math.max(0, Math.min(100, success + bonus));
        }
    }

    /** 판매 묶음: {@code amount}개를 {@code price}원에. */
    public record Bundle(int amount, long price) {
        public Bundle {
            if (amount < 1 || amount > 64) {
                throw new IllegalArgumentException("묶음 수량은 1~64개여야 합니다: " + amount);
            }
            if (price < 1 || price > 100_000_000) {
                throw new IllegalArgumentException("묶음 가격은 1~100,000,000원이어야 합니다: " + price);
            }
        }
    }

    /** 감정 한 건의 결과. */
    public sealed interface Verdict {
        /** 성공: 대상·돋보기를 1개씩 쓰고 보상을 준다. {@code rewards}가 비면 꽝(성공은 성공이다). */
        record Success(Map<String, Integer> rewards) implements Verdict {
            public Success {
                rewards = Collections.unmodifiableMap(new LinkedHashMap<>(rewards));
            }
        }

        /** 실패: 보상 없음. 파괴되지 않은 쪽은 돌려준다(쓰지 않는다). */
        record Failure(boolean targetDestroyed, boolean magnifierDestroyed) implements Verdict {}
    }

    /**
     * 성공 여부를 한 번 판정하고, 성공이면 보상을 추첨하고 실패면 대상·돋보기 파괴를 각각 판정한다.
     *
     * @param bonus 직접 감정의 등급 보너스(%p). 대리 감정은 0
     * @param buffs 직접 감정에 적용할 버프. 대리 감정은 {@link WorkBuffs#NONE} (APPR-REQ-010)
     */
    public static Verdict judge(Odds odds, Appraisal rewards, double bonus, WorkBuffs buffs, RandomGenerator random) {
        if (random.nextDouble() * 100 < odds.success(bonus + buffs.value(WorkBuffs.Part.SUCCESS))) {
            return new Verdict.Success(buffed(rewards.roll(random), buffs, random));
        }
        boolean target = random.nextDouble() * 100
                < BuffMath.protectedDestroy(odds.destroyTarget(), buffs.value(WorkBuffs.Part.PROTECT));
        boolean magnifier = random.nextDouble() * 100
                < BuffMath.protectedDestroy(odds.destroyMagnifier(), buffs.value(WorkBuffs.Part.PROTECT_TOOL));
        return new Verdict.Failure(target, magnifier);
    }

    /** 추가 획득은 얻은 것 가운데 한 종류에 +1개, 2배 획득은 종류마다 따로 판정한다. 꽝이면 늘릴 것이 없다. */
    private static Map<String, Integer> buffed(Map<String, Integer> contents, WorkBuffs buffs, RandomGenerator random) {
        if (contents.isEmpty()) {
            return contents;
        }
        var result = new LinkedHashMap<>(contents);
        if (buffs.extra(random)) {
            result.merge(List.copyOf(contents.keySet()).get(random.nextInt(contents.size())), 1, Integer::sum);
        }
        return buffs.doubled(result, random);
    }

    /** 직접 감정 경험치: 성공이면 대상의 성공 경험치(보상 추첨 횟수와 무관하게 한 번), 실패면 {@link #failureXp}. */
    public int experience(String target, Verdict verdict) {
        return verdict instanceof Verdict.Success ? odds.get(target).successXp() : failureXp;
    }

    /** 보상표와 감정 확률이 같은 대상을 가리키는지 확인한다. 어긋나면 {@link IllegalArgumentException}. */
    public void requireSameTargets(Map<String, Appraisal> appraisals) {
        if (!odds.keySet().equals(appraisals.keySet())) {
            throw new IllegalArgumentException("appraisal.targets와 appraisals의 감정 대상이 다릅니다: " + odds.keySet()
                    + " / " + appraisals.keySet());
        }
    }
}
