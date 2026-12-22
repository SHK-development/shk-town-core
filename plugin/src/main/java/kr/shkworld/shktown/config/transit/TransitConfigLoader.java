package kr.shkworld.shktown.config.transit;

import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.transit.TransitConfig;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashMap;
import java.util.Map;

/** {@code transit.yml}의 YAML을 core 설정 모델로 넘긴다. 검증과 경고는 {@link TransitConfig#parse}가 한다. */
public final class TransitConfigLoader {
    private TransitConfigLoader() {}

    /** 약도 파일 경로가 있는 키. 값은 서버 plugins 폴더 아래 경로다. */
    static final String MAP_FILE = "taxi.map-file";

    public static TransitConfig load(YamlConfiguration yaml, LocationRegistry registry) {
        return load(yaml, new YamlConfiguration(), registry);
    }

    /** @param taxiMap 약도 파일의 내용. 비어 있으면 약도를 쓰지 않는다 */
    public static TransitConfig load(YamlConfiguration yaml, YamlConfiguration taxiMap, LocationRegistry registry) {
        var root = Locations.map(yaml);
        if (root.get("taxi") instanceof Map<?, ?> taxi) {
            var withMap = new LinkedHashMap<Object, Object>(taxi);
            withMap.put("map", Locations.map(taxiMap));
            root.put("taxi", withMap);
        }
        return TransitConfig.parse(root, registry);
    }
}
