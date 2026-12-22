package kr.shkworld.shktown.config;

import org.bukkit.configuration.ConfigurationSection;

import java.util.List;

/**
 * 동작을 확인한 외부 플러그인 버전 (config.yml {@code verified-versions}). 설치된 버전이 목록에 정확히 있어야 관련 거래를 켠다.
 * 서버를 켤 때만 판단하므로 바꾸면 재시작해야 한다. 새 버전은 영수증·거래 동작을 확인한 뒤 목록에 넣는다.
 */
public enum VerifiedVersions {
    /** 영수증 결제: 목록에 없으면 물건 구매·승급·송금을 막는다. */
    MEOWECO("meoweco", List.of("26.11.0", "26.11.1")),
    /** 상점 보호: 목록에 없으면 모든 상점 거래를 막는다. */
    ULTIMATESHOP("ultimateshop", List.of("5.4.0"));

    private static final String SECTION = "verified-versions";

    private final String key;
    private final List<String> defaults;

    VerifiedVersions(String name, List<String> defaults) {
        this.key = SECTION + "." + name;
        this.defaults = defaults;
    }

    /** 안내 문구에 쓰는 설정 위치. */
    public String key() {
        return key;
    }

    /** 설정한 버전 목록. 키가 없는 예전 config.yml이면 기본 목록. */
    public List<String> list(ConfigurationSection config) {
        return config.isSet(key) ? List.copyOf(config.getStringList(key)) : defaults;
    }

    public boolean includes(ConfigurationSection config, String version) {
        return version != null && list(config).contains(version);
    }
}
