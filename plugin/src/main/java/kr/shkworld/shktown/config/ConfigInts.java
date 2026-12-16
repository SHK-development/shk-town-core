package kr.shkworld.shktown.config;

import org.bukkit.configuration.ConfigurationSection;

/**
 * 설정의 정수 값. {@code getInt}는 "5만" 같은 문자열을 0으로, 5000000000을 잘린 값으로, 2.9를 2로 조용히 바꾼다 (QA N7).
 * 그러면 가격이 0(무료)이 되는 식으로 경제 값이 틀어지므로, YAML에 정수(int 범위)로 적힌 값만 받고 나머지는 설정 오류로 거부한다.
 */
public final class ConfigInts {
    private ConfigInts() {}

    /** 정수가 아니거나 없으면 {@link IllegalArgumentException}. */
    public static int require(ConfigurationSection section, String key) {
        if (!section.isInt(key)) {
            String path = section.getCurrentPath() == null || section.getCurrentPath().isEmpty()
                    ? key : section.getCurrentPath() + "." + key;
            throw new IllegalArgumentException("정수 설정이 필요합니다(소수·문자·int 범위 초과 불가): " + path
                    + " = " + section.get(key));
        }
        return section.getInt(key);
    }

    /** 키가 없으면 기본값, 있으면 {@link #require}와 같다. */
    public static int optional(ConfigurationSection section, String key, int fallback) {
        return section.contains(key) ? require(section, key) : fallback;
    }

    /** 금액처럼 long인 값. 키가 없으면 기본값, 정수(int·long)가 아니면 거부한다. */
    public static long optionalLong(ConfigurationSection section, String key, long fallback) {
        if (!section.contains(key)) {
            return fallback;
        }
        if (!section.isInt(key) && !section.isLong(key)) {
            require(section, key); // 같은 오류 문구로 거부
        }
        return section.getLong(key);
    }
}
