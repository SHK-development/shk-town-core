package kr.shkworld.shktown.core.notice;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 폰 공지 하나 (notices.yml). */
public record Notice(String id, String title, String date, String body) {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    /** 읽은 결과와 경고. 잘못된 항목(id 형식·중복, 제목 없음)은 건너뛴다. 파일 순서(위가 최신)를 지킨다. */
    public record Loaded(List<Notice> notices, List<String> warnings) {}

    public static Loaded parse(List<? extends Map<?, ?>> entries) {
        var notices = new ArrayList<Notice>();
        var warnings = new ArrayList<String>();
        var seen = new HashSet<String>();
        int index = 0;
        for (var entry : entries) {
            index++;
            var id = text(entry, "id");
            if (!ID.matcher(id).matches() || !seen.add(id)) {
                warnings.add("notices[" + index + "]: id가 없거나 형식이 틀렸거나 중복입니다 (" + id + ")");
                continue;
            }
            var title = text(entry, "title");
            if (title.isEmpty()) {
                warnings.add("notices[" + index + "] " + id + ": title이 없습니다");
                continue;
            }
            notices.add(new Notice(id, title, text(entry, "date"), text(entry, "body")));
        }
        return new Loaded(List.copyOf(notices), List.copyOf(warnings));
    }

    private static String text(Map<?, ?> entry, String key) {
        var value = entry.get(key);
        if (value instanceof java.util.Date date) {
            // 따옴표 없는 날짜(2026-12-20)는 YAML이 날짜 값으로 읽는다.
            return date.toInstant().atZone(java.time.ZoneOffset.UTC).toLocalDate().toString();
        }
        return value == null ? "" : String.valueOf(value).trim();
    }
}
