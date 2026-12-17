package kr.shkworld.shktown.config.transit;

import kr.shkworld.shktown.config.location.Locations;
import kr.shkworld.shktown.core.location.LocationRegistry;
import kr.shkworld.shktown.core.transit.TransitConfig;
import org.bukkit.configuration.file.YamlConfiguration;

/** {@code transit.yml}의 YAML을 core 설정 모델로 넘긴다. 검증과 경고는 {@link TransitConfig#parse}가 한다. */
public final class TransitConfigLoader {
    private TransitConfigLoader() {}

    public static TransitConfig load(YamlConfiguration yaml, LocationRegistry registry) {
        return TransitConfig.parse(Locations.map(yaml), registry);
    }
}
