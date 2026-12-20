package kr.shkworld.shktown.config.theft;

import kr.shkworld.shktown.config.location.LocationRefs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * theft-sites.yml의 자판기 목록(vending). 항목은 "world,x,y,z" 좌표 문자열(명령으로 등록) 또는 {@code {ref: <지점 id>}}
 * (locations.yml 지점이 놓인 블록)이다. ref는 읽을 때 블록 키로 풀고, 저장할 때는 풀린 좌표가 아니라 ref 그대로 되돌려 쓴다
 * (좌표를 locations.yml에서만 바꿀 수 있도록).
 *
 * @param keys    등록된 자판기 블록 키 (좌표 항목 + 풀린 ref)
 * @param refKeys 풀린 ref의 블록 키 → 지점 id. 명령으로 해제할 수 없다 (파일에서 지운다)
 * @param refs    파일에 적힌 ref 지점 id 전부 (풀리지 않아 건너뛴 것도 포함 — 저장해도 지워지지 않게)
 */
public record TheftSiteList(Set<String> keys, Map<String, String> refKeys, List<String> refs) {
    /**
     * @param raw  vending 목록 원본 (없으면 빈 목록)
     * @param refs ref를 푸는 위치 레지스트리. 풀 수 없는 ref와 알 수 없는 항목은 경고하고 그 항목만 건너뛴다
     */
    public static TheftSiteList parse(List<?> raw, LocationRefs refs) {
        var keys = new LinkedHashSet<String>();
        var refKeys = new LinkedHashMap<String, String>();
        var refIds = new ArrayList<String>();
        for (var entry : raw) {
            var ref = LocationRefs.refOf(entry);
            if (ref != null && ref.isEmpty()) {
                refs.warn("theft-sites.yml vending: 빈 {ref: ''} 항목을 건너뜁니다 (저장하면 사라집니다)");
            } else if (ref != null) {
                if (!refIds.contains(ref)) {
                    refIds.add(ref);
                    refs.blockKey(ref, "theft-sites.yml vending").ifPresent(key -> {
                        keys.add(key);
                        refKeys.put(key, ref);
                    });
                }
            } else if (entry instanceof String key && !key.isBlank()) {
                keys.add(key);
            } else {
                refs.warn("theft-sites.yml vending: 알 수 없는 항목 " + entry + "을(를) 건너뜁니다 (저장하면 사라집니다)");
            }
        }
        return new TheftSiteList(keys, refKeys, refIds);
    }

    /** 저장할 vending 목록: 파일에 있던 ref 항목은 그대로, 그 밖의 등록 자판기는 좌표 문자열로. */
    public static List<Object> toFile(Collection<String> siteKeys, Map<String, String> refKeys, List<String> refIds) {
        var result = new ArrayList<Object>();
        refIds.forEach(id -> result.add(Map.of("ref", id)));
        siteKeys.stream().filter(key -> !refKeys.containsKey(key)).forEach(result::add);
        return result;
    }
}
