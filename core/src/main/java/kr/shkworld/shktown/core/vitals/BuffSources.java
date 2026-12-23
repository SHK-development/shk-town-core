package kr.shkworld.shktown.core.vitals;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 버프 출처(음식·음료, 장비 등)를 더해 하나로 읽는 창구 (버프 통합표 적용 규칙 "효과 출처"). 출처는 저마다 자기 버프만 돌려주고,
 * 판정하는 쪽은 출처를 몰라도 된다. 라이센스 등급 효과는 각 콘텐츠의 기본값에 이미 들어 있어 출처로 넣지 않는다.
 */
public final class BuffSources implements BuffLookup {
    private final List<BuffLookup> sources = new CopyOnWriteArrayList<>();
    private volatile Map<BuffEffect, Double> caps = Map.of();

    public void add(BuffLookup source) {
        sources.add(source);
    }

    /** 효과별 합계 상한 (운영자 설정). 없는 효과는 상한이 없다. */
    public void caps(Map<BuffEffect, Double> caps) {
        this.caps = Map.copyOf(caps);
    }

    @Override
    public double total(UUID player, BuffEffect effect) {
        double sum = 0;
        for (var source : sources) {
            sum += source.total(player, effect);
        }
        var cap = caps.get(effect);
        return cap == null ? sum : Math.min(cap, sum);
    }

    @Override
    public void spendUse(UUID player, BuffEffect effect) {
        sources.forEach(source -> source.spendUse(player, effect));
    }
}
