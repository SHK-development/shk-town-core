package kr.shkworld.shktown.core.pawn;

import java.util.function.Consumer;

/**
 * 전당포 화면 설정 (config.yml pawnshop). NPC가 {@code shkpawn open}을 부르면 어느 화면을 여는가, 그리고 플레이어 명령의 사용 조건.
 *
 * @param glyphwork      true면 Glyphwork 화면({@code shkui open <menu>}), false면 상자 화면
 * @param menu           Glyphwork 메뉴 이름
 * @param sessionSeconds 마지막으로 화면을 열거나 명령을 쓴 뒤 명령을 쓸 수 있는 시간(초, {@link PawnAccess})
 * @param radius         화면을 연 자리에서 명령을 쓸 수 있는 거리(칸)
 */
public record PawnScreenSettings(boolean glyphwork, String menu, long sessionSeconds, double radius) {
    public static final String CHEST = "chest";
    public static final String GLYPHWORK = "glyphwork";
    public static final PawnScreenSettings DEFAULTS = new PawnScreenSettings(false, "shk-pawnshop", 600, 8);

    /** 잘못된 값은 기본값으로 바꾸고 {@code warn}으로 알린다 (전당포를 못 쓰게 만들지 않는다). */
    public static PawnScreenSettings parse(String screen, String menu, long sessionSeconds, double radius,
                                           Consumer<String> warn) {
        boolean glyphwork = false;
        if (screen != null && screen.equalsIgnoreCase(GLYPHWORK)) {
            glyphwork = true;
        } else if (screen != null && !screen.equalsIgnoreCase(CHEST)) {
            warn.accept("pawnshop.screen은 chest 또는 glyphwork여야 합니다(" + screen + "). chest를 씁니다.");
        }
        if (menu == null || menu.isBlank()) {
            warn.accept("pawnshop.glyphwork-menu가 비어 있어 " + DEFAULTS.menu() + "를 씁니다.");
            menu = DEFAULTS.menu();
        }
        if (sessionSeconds < 10 || sessionSeconds > 86_400) {
            warn.accept("pawnshop.command-session-seconds는 10~86400이어야 합니다(" + sessionSeconds + "). "
                    + DEFAULTS.sessionSeconds() + "을 씁니다.");
            sessionSeconds = DEFAULTS.sessionSeconds();
        }
        if (!(radius >= 1) || radius > 64) {
            warn.accept("pawnshop.command-radius는 1~64여야 합니다(" + radius + "). " + DEFAULTS.radius() + "을 씁니다.");
            radius = DEFAULTS.radius();
        }
        return new PawnScreenSettings(glyphwork, menu.trim(), sessionSeconds, radius);
    }
}
