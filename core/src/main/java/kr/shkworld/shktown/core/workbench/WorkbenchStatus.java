package kr.shkworld.shktown.core.workbench;

/**
 * UI에 넘기는 읽기 전용 상태 (Core GUI·Glyphwork·HUD 공용). 생산 엔진은 이 값만 내보내고 화면을 알지 못한다.
 *
 * @param state     idle | running | stopped
 * @param recipe    레시피 ID (없으면 빈 문자열)
 * @param progress  현재 주기 진행률 0.0~1.0
 * @param reason    멈춘 이유 (state가 stopped일 때만, 아니면 빈 문자열). {@link StopReason} 소문자
 * @param last      직전 생산 결과 success | failure | 빈 문자열
 */
public record WorkbenchStatus(String station, String stationName, String recipe, String recipeName, String state,
                              double progress, double elapsedSeconds, double cycleSeconds, int produced, int failed,
                              double successRate, String reason, String last) {
    public static WorkbenchStatus closed() {
        return new WorkbenchStatus("", "", "", "", "closed", 0, 0, 0, 0, 0, 0, "", "");
    }
}
