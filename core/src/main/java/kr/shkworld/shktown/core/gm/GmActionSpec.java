package kr.shkworld.shktown.core.gm;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * GM 화면에서 실행하는 동작 하나 (T-CORE-037, POL-101 ②, operations.md 8.3). config.yml {@code gm.actions.<id>}에서 읽는다.
 * 동작은 기존 명령을 GM 본인 권한으로 부르는 명령 줄 틀이다. 같은 로직을 다시 만들지 않는다.
 *
 * <p>틀의 자리: {@code {target}} 조회 대상 이름, {@code {1}}~{@code {9}} 메뉴 버튼이 넘긴 값({@code /shkgm act <id> 값...}),
 * {@code {input}} 채팅으로 받은 숫자, {@code {reason}} 사유.
 *
 * @param id         동작 ID (메뉴 버튼의 {@code /shkgm act <id>})
 * @param label      확인 화면에 보일 동작 이름
 * @param content    확인 화면에 보일 내용 틀 ({@code {1}}·{@code {input}} 치환). 비면 label
 * @param command    실행할 명령 줄 틀 (앞의 {@code /} 없이)
 * @param audit      기록 방식
 * @param reasons    대표 사유 그룹 (config {@code admin-audit.reasons}의 키)
 * @param permission 확인 화면을 열기 전에 GM에게 확인할 권한. 비면 명령에 등록된 권한으로 확인한다
 * @param input      채팅으로 받을 값
 * @param prompt     채팅 입력 안내에 보일 값 이름 (예: 지급할 금액)
 * @param names      버튼 값 {@code {1}}, {@code {2}}...의 종류 ({@link #NAME_KINDS}). 확인 화면이 코드 대신 한국어 이름을 보인다.
 *                   비거나 짧으면 나머지 값은 그대로 보인다
 */
public record GmActionSpec(String id, String label, String content, String command, Audit audit, String reasons,
                           String permission, Input input, String prompt, List<String> names) {
    /** {@link #names}에 쓸 수 있는 값: 라이센스 ID, 공무직 기관 ID, 직급 코드(앞에 기관 값이 있어야 한다). */
    public static final List<String> NAME_KINDS = List.of("license", "agency", "rank");

    /** 메뉴 버튼이 넘기는 값: 라이센스 ID·기관·직급 같은 낱말 하나. 공백·명령 구분 문자는 받지 않는다. */
    private static final Pattern ARGUMENT = Pattern.compile("[\\p{L}\\p{N}_-]{1,32}");
    private static final Pattern SLOT = Pattern.compile("\\{([1-9])}");

    /** 기록 방식. */
    public enum Audit {
        /** SHK 관리 명령: 사유를 명령 끝에 붙여 부르고, 명령이 스스로 사유를 확인하고 기록한다 (경로는 gui로 남는다). */
        COMMAND,
        /** 기성 플러그인 명령: 사유를 받지 않는 명령이라 Core가 {@code gm.<id>}로 기록한 뒤 부른다. */
        GUI,
        /** 보기만 하는 명령 (예: 마지막 접속): 확인·사유 없이 바로 부르고 기록하지 않는다. */
        NONE
    }

    public GmActionSpec(String id, String label, String content, String command, Audit audit, String reasons,
                        String permission, Input input, String prompt) {
        this(id, label, content, command, audit, reasons, permission, input, prompt, List.of());
    }

    public enum Input { NONE, NUMBER }

    public GmActionSpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(audit, "audit");
        Objects.requireNonNull(input, "input");
        if (!ARGUMENT.matcher(id).matches()) {
            throw new IllegalArgumentException("동작 ID는 영문·숫자·-·_ 낱말이어야 합니다: " + id);
        }
        if (command == null || command.isBlank() || command.startsWith("/")) {
            throw new IllegalArgumentException(id + ": command가 비었거나 /로 시작합니다.");
        }
        if (!command.contains("{target}")) {
            throw new IllegalArgumentException(id + ": command에 {target}이 없습니다.");
        }
        if (audit == Audit.COMMAND && !command.strip().endsWith("{reason}")) {
            throw new IllegalArgumentException(id + ": SHK 명령 동작은 command가 {reason}으로 끝나야 합니다 (사유는 명령 끝).");
        }
        if (audit != Audit.COMMAND && command.contains("{reason}")) {
            throw new IllegalArgumentException(id + ": audit: " + audit.name().toLowerCase(Locale.ROOT)
                    + " 동작의 command에는 {reason}을 넣지 않습니다.");
        }
        if ((input == Input.NUMBER) != command.contains("{input}")) {
            throw new IllegalArgumentException(id + ": input: number와 command의 {input}은 함께 써야 합니다.");
        }
        if (audit == Audit.NONE && input != Input.NONE) {
            throw new IllegalArgumentException(id + ": audit: none 동작은 확인 없이 바로 부르므로 input을 쓰지 않습니다.");
        }
        if (audit != Audit.NONE && (reasons == null || reasons.isBlank())) {
            throw new IllegalArgumentException(id + ": reasons(대표 사유 그룹)가 없습니다.");
        }
        names = names == null ? List.of() : List.copyOf(names);
        for (int i = 0; i < names.size(); i++) {
            var kind = names.get(i);
            if (!NAME_KINDS.contains(kind)) {
                throw new IllegalArgumentException(id + ": names의 " + kind + "은(는) 쓸 수 없습니다 " + NAME_KINDS);
            }
            if (kind.equals("rank") && !names.subList(0, i).contains("agency")) {
                throw new IllegalArgumentException(id + ": names의 rank 앞에 agency가 있어야 합니다.");
            }
        }
        reasons = reasons == null ? "" : reasons.strip();
        label = label == null || label.isBlank() ? id : label.strip();
        content = content == null || content.isBlank() ? label : content.strip();
        command = command.strip();
        permission = permission == null ? "" : permission.strip();
        prompt = prompt == null || prompt.isBlank() ? "값" : prompt.strip();
    }

    /** 메뉴 버튼이 넘겨야 하는 값의 수 (틀에 쓴 가장 큰 {@code {n}}). */
    public int arguments() {
        int max = 0;
        var slots = SLOT.matcher(command + " " + content);
        while (slots.find()) {
            max = Math.max(max, slots.group(1).charAt(0) - '0');
        }
        return max;
    }

    /** 값이 낱말 규칙에 맞는가 (명령 줄에 그대로 들어간다). */
    public static boolean validArgument(String value) {
        return value != null && ARGUMENT.matcher(value).matches();
    }

    /** 명령의 첫 낱말 (권한·등록 여부 확인용, 소문자). */
    public String commandName() {
        var first = command.split(" ", 2)[0];
        return first.toLowerCase(Locale.ROOT);
    }

    /** 관리 기록의 행위 키 (기성 플러그인 동작만 쓴다). */
    public String actionKey() {
        return "gm." + id;
    }

    /** 실행할 명령 줄. {@code reason}은 COMMAND 방식에서만 쓴다. */
    public String render(String target, List<String> args, String inputValue, String reason) {
        return fill(command, target, args, inputValue).replace("{reason}", reason == null ? "" : reason).strip();
    }

    /**
     * 확인 화면의 내용. 숫자 값은 천 단위 쉼표로 보이고, 아직 입력하지 않은 숫자는 {@code ?}로 보인다.
     *
     * @param args 버튼 값 (보일 모양: 이름을 붙였으면 붙인 값)
     */
    public String describe(List<String> args, String inputValue) {
        var shown = inputValue == null ? "?" : GmPendingActions.grouped(inputValue);
        return fill(content, "", args, shown);
    }

    private static String fill(String template, String target, List<String> args, String inputValue) {
        var out = template.replace("{target}", target);
        for (int i = 0; i < args.size(); i++) {
            out = out.replace("{" + (i + 1) + "}", args.get(i));
        }
        return out.replace("{input}", inputValue == null ? "" : inputValue);
    }
}
