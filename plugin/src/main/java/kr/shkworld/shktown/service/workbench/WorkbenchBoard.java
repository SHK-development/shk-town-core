package kr.shkworld.shktown.service.workbench;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 작업대 Glyphwork 화면에 보일 값 (읽기 전용). 메인 스레드에서 만들고 placeholder는 아무 스레드에서나 읽는다.
 * 진행 시간처럼 계속 바뀌는 값은 {@link WorkbenchStatus}에 있다.
 *
 * @param filter all, favorite, craftable
 * @param page   1부터
 * @param count  지금 필터에 맞는 레시피 수
 * @param rows   이 쪽의 레시피
 * @param inputs 고른 레시피에 드는 것 (망치와 도면 포함)
 * @param rewards 고른 레시피에서 나올 수 있는 것
 * @param detail 고른 레시피와 방금 끝난 회차의 값. 열쇠는 placeholder 이름과 같다
 */
public record WorkbenchBoard(String filter, int page, int pages, int count, List<Row> rows, List<Input> inputs,
                             List<Reward> rewards, Map<String, String> detail) {
    /** 한 쪽에 보이는 레시피 수. 화면 메뉴의 줄 수와 같다. */
    public static final int ROWS = 6;

    private static final Pattern ROW = Pattern.compile("list_([1-9])_(id|icon|name|status|note|favorite)");
    private static final Pattern INPUT = Pattern.compile("input_([1-9]|10)_(icon|name|required|owned|enough)");

    private static final Pattern REWARD = Pattern.compile("reward_([1-9])_(icon|name|count|rate)");

    public enum Status { OK, SHORT, LOCKED }

    public record Row(String id, String icon, String name, Status status, String note, boolean favorite) {}

    public record Input(String icon, String name, int required, int owned) {
        public int lacking() {
            return Math.max(0, required - owned);
        }
    }

    /**
     * @param count 나올 개수. 항상 나오면 "1", 아니면 "0-3"
     * @param rate  확률(%). 확률을 숨기는 설정이면 빈 글
     */
    public record Reward(String icon, String name, String count, String rate) {}

    public WorkbenchBoard {
        rows = List.copyOf(rows);
        inputs = List.copyOf(inputs);
        rewards = List.copyOf(rewards);
        detail = Map.copyOf(detail);
    }

    /** @return 이 화면이 다루지 않는 키면 null. 쓰지 않는 줄은 빈 문자열 */
    public String value(String key) {
        var row = ROW.matcher(key);
        if (row.matches()) {
            int index = Integer.parseInt(row.group(1)) - 1;
            return index < rows.size() ? value(rows.get(index), row.group(2)) : "";
        }
        var input = INPUT.matcher(key);
        if (input.matches()) {
            int index = Integer.parseInt(input.group(1)) - 1;
            return index < inputs.size() ? value(inputs.get(index), input.group(2)) : "";
        }
        var reward = REWARD.matcher(key);
        if (reward.matches()) {
            int index = Integer.parseInt(reward.group(1)) - 1;
            return index < rewards.size() ? value(rewards.get(index), reward.group(2)) : "";
        }
        return switch (key) {
            case "filter" -> filter;
            case "page" -> String.valueOf(page);
            case "pages" -> String.valueOf(pages);
            case "list_count" -> String.valueOf(count);
            case "input_count" -> String.valueOf(inputs.size());
            case "reward_count" -> String.valueOf(rewards.size());
            default -> detail.get(key);
        };
    }

    private static String value(Row row, String field) {
        return switch (field) {
            case "id" -> row.id();
            case "icon" -> row.icon();
            case "name" -> row.name();
            case "status" -> row.status().name().toLowerCase(java.util.Locale.ROOT);
            case "note" -> row.note();
            default -> row.favorite() ? "yes" : "no";
        };
    }

    private static String value(Input input, String field) {
        return switch (field) {
            case "icon" -> input.icon();
            case "name" -> input.name();
            case "required" -> String.valueOf(input.required());
            case "owned" -> String.valueOf(input.owned());
            default -> input.lacking() == 0 ? "yes" : "no";
        };
    }

    private static String value(Reward reward, String field) {
        return switch (field) {
            case "icon" -> reward.icon();
            case "name" -> reward.name();
            case "count" -> reward.count();
            default -> reward.rate();
        };
    }

    /** 정수면 소수 없이, 아니면 소수 한 자리. */
    public static String seconds(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    /** 소수점을 버린다. 보너스를 더하며 생긴 오차로 1이 깎이지는 않게 한다. */
    public static String percent(double value) {
        return String.valueOf((int) Math.floor(value + 1e-9));
    }

    /** 진행률(0.0~1.0)을 0~100으로. 막대가 부드럽게 차도록 소수 첫째 자리까지 적고 그 아래는 버린다. */
    public static String progress(double value) {
        return seconds(Math.floor(value * 1000 + 1e-9) / 10);
    }

    /** 화면 그림 이름: 아이템 ID에서 이름공간을 뗀 것. */
    public static String icon(String itemId) {
        return itemId.substring(itemId.indexOf(':') + 1);
    }
}
