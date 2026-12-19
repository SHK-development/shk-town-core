package kr.shkworld.shktown.core.common;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 플레이어별 UI 글꼴 선택지 (설정 {@code ui.fonts}, {@code ui.default-font}). Bukkit에 의존하지 않는 규칙만 둔다.
 * 목록의 첫 항목은 "기본 메뉴" 글꼴이다: 그 글꼴의 메뉴 이름에는 접미사가 붙지 않는다.
 *
 * @param fonts       허용하는 글꼴 ID (소문자 영문·숫자·밑줄·하이픈, 중복 없음, 1개 이상)
 * @param defaultFont 저장된 값이 없을 때 쓰는 글꼴 ID (목록 안에 있어야 한다)
 */
public record FontChoices(List<String> fonts, String defaultFont) {
    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern MENU = Pattern.compile("[a-z0-9_-]{1,64}");

    public FontChoices {
        fonts = List.copyOf(fonts);
        if (fonts.isEmpty()) {
            throw new IllegalArgumentException("글꼴이 하나 이상 필요합니다.");
        }
        for (var font : fonts) {
            if (!ID.matcher(font).matches()) {
                throw new IllegalArgumentException("글꼴 ID는 소문자 영문·숫자·_·-만 쓸 수 있습니다: " + font);
            }
        }
        if (fonts.stream().distinct().count() != fonts.size()) {
            throw new IllegalArgumentException("글꼴 ID가 중복되었습니다.");
        }
        if (!fonts.contains(defaultFont)) {
            throw new IllegalArgumentException("기본 글꼴이 글꼴 목록에 없습니다: " + defaultFont);
        }
    }

    public boolean valid(String font) {
        return font != null && fonts.contains(font);
    }

    /** 저장된 값이 허용 목록에 있으면 그 값, 없거나 모르는 값이면 기본 글꼴. */
    public String resolve(String stored) {
        return valid(stored) ? stored : defaultFont;
    }

    /** 첫 글꼴은 기본 이름 그대로, 나머지는 {@code <기본이름>-<글꼴ID>}. 메뉴 이름 형식이 아니면 null. */
    public String menuName(String base, String font) {
        if (base == null || !MENU.matcher(base).matches() || !valid(font)) {
            return null;
        }
        return font.equals(fonts.getFirst()) ? base : base + "-" + font;
    }

    /** 모든 글꼴의 메뉴 이름 (글꼴 목록 순서). 메뉴 이름 형식이 아니면 빈 목록. */
    public List<String> menuNames(String base) {
        if (base == null || !MENU.matcher(base).matches()) {
            return List.of();
        }
        return fonts.stream().map(font -> menuName(base, font)).toList();
    }
}
