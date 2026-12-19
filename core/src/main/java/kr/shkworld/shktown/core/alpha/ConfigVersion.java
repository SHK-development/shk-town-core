package kr.shkworld.shktown.core.alpha;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 설정 파일 하나의 버전: 파일 내용의 SHA-256(앞 {@value #HASH_LENGTH}자)과 그 시점에 적용된 값 (POL-110 D, alpha-data.md).
 * 시간 배율(time.yml)처럼 분석 결과를 해석하려면 "그때 어떤 설정이었나"가 필요한 파일에 쓴다. 이벤트 행마다 해시를 붙이지 않고
 * 스냅샷 시각으로 조인한다.
 *
 * @param name    설정 이름 (파일 이름, 예: time.yml)
 * @param sha256  파일 내용 SHA-256의 앞 {@value #HASH_LENGTH}자 (16진수 소문자)
 * @param applied 적용된 값 (키 → 값 문자열). 파일에 적힌 값이 아니라 실제로 쓰이는 값이다 (잘못된 값은 대체된 값)
 * @param content 파일 원문 (해시의 원본, 나중에 설정을 되살펴보는 용도)
 */
public record ConfigVersion(String name, String sha256, SortedMap<String, String> applied, String content) {
    public static final int HASH_LENGTH = 12;
    /** {@code config_snapshots.applied} 열 길이. 넘으면 뒤를 자른다. */
    public static final int MAX_APPLIED = 500;
    /** {@code config_snapshots.content} 열(TEXT)의 한도(문자). 넘으면 뒤를 자른다. */
    public static final int MAX_CONTENT = 60_000;

    public ConfigVersion {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(sha256, "sha256");
        applied = java.util.Collections.unmodifiableSortedMap(new TreeMap<>(applied));
        Objects.requireNonNull(content, "content");
    }

    /** 파일 내용(UTF-8 바이트 그대로)의 SHA-256 앞 {@value #HASH_LENGTH}자. */
    public static String hashOf(byte[] bytes) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            var hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.substring(0, HASH_LENGTH);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256을 쓸 수 없습니다", impossible);
        }
    }

    public static ConfigVersion of(String name, byte[] bytes, Map<String, String> applied) {
        return new ConfigVersion(name, hashOf(bytes), new TreeMap<>(applied), new String(bytes, StandardCharsets.UTF_8));
    }

    /** {@code key=value,key=value} (키 순서). {@link #MAX_APPLIED}자를 넘으면 자른다. */
    public String appliedText() {
        var text = new StringBuilder();
        applied.forEach((key, value) -> text.append(text.isEmpty() ? "" : ",").append(key).append('=').append(value));
        return text.length() <= MAX_APPLIED ? text.toString() : text.substring(0, MAX_APPLIED);
    }

    /** 스냅샷 열 길이에 맞춰 자른 원문. */
    public String storedContent() {
        return content.length() <= MAX_CONTENT ? content : content.substring(0, MAX_CONTENT);
    }

    /**
     * 운영 감사 기록(admin_actions before/after)에 넣을 문구: 해시와, 상대와 값이 다른 키만 ({@code fishing=0.1}).
     * 키가 같고 해시만 다르면(주석 수정 등) 해시만 적는다. {@code other}가 null이면(이전 값을 모름) 해시만 적는다.
     */
    public String describeAgainst(ConfigVersion other) {
        var changed = new ArrayList<String>();
        if (other != null) {
            var keys = new TreeMap<String, Boolean>();
            applied.keySet().forEach(key -> keys.put(key, true));
            other.applied.keySet().forEach(key -> keys.put(key, true));
            for (var key : keys.keySet()) {
                var mine = applied.get(key);
                if (!Objects.equals(mine, other.applied.get(key))) {
                    changed.add(key + "=" + (mine == null ? "없음" : mine));
                }
            }
        }
        var text = changed.isEmpty() ? sha256 : sha256 + " " + String.join(", ", changed);
        return text.length() <= 500 ? text : text.substring(0, 500);
    }
}
