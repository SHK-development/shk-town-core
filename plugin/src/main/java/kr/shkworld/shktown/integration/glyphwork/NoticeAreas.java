package kr.shkworld.shktown.integration.glyphwork;

import kr.shkworld.shktown.service.phone.PhoneToast;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Glyphwork 메뉴 파일마다 있는 안내 칸의 크기. 메뉴가 쓰는 {@code %shktown_msg_(phone|wide)_<줄 수>_<n>%}에서 읽으므로 메뉴에 안내
 * 칸을 더하거나 크기를 바꿔도 코드를 고치지 않는다. 메인 스레드에서만 부른다.
 */
final class NoticeAreas {
    private static final Pattern SIZED = Pattern.compile("%shktown_msg_(phone|wide)_([1-9])_[1-9]%");

    /** @param lines 0이면 안내 칸이 없다 */
    record Area(boolean wide, int lines) {
        static final Area NONE = new Area(false, 0);

        boolean fits(String notice) {
            return lines > 0 && PhoneToast.fits(notice, wide, lines);
        }
    }

    private record Read(FileTime modified, Area area) {
    }

    private final Path menus;
    private final Map<String, Read> read = new HashMap<>();

    NoticeAreas(Path menus) {
        this.menus = menus;
    }

    /** 파일이 바뀌면 다시 읽는다. 읽지 못하면 안내 칸이 없는 것으로 보아 안내가 채팅으로 간다. */
    Area of(String menu) {
        try {
            var file = menus.resolve(menu + ".yml");
            var modified = Files.getLastModifiedTime(file);
            var known = read.get(menu);
            if (known == null || !known.modified().equals(modified)) {
                known = new Read(modified, parse(Files.readString(file, StandardCharsets.UTF_8)));
                read.put(menu, known);
            }
            return known.area();
        } catch (IOException | RuntimeException e) {
            return Area.NONE;
        }
    }

    /** 한 메뉴에 칸이 여러 크기면 가장 큰 것을 쓴다 (쪽마다 다른 폰 화면). */
    static Area parse(String yaml) {
        var best = Area.NONE;
        var matcher = SIZED.matcher(yaml);
        while (matcher.find()) {
            int lines = Integer.parseInt(matcher.group(2));
            if (lines > best.lines()) {
                best = new Area(matcher.group(1).equals("wide"), lines);
            }
        }
        return best;
    }
}
