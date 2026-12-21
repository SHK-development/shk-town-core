package kr.shkworld.shktown.command.license;

import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** /라이센스 승급 <직업>이 기존 승급 명령으로 넘어가는지 (LICENSE-REQ-031). */
class LicenseNotebookCommandTest {
    @Test
    void everyNotebookJobMapsToItsPromotionCommand() {
        assertEquals(Optional.of("채광승급"), LicenseNotebookCommand.promoteCommand("채광"));
        assertEquals(Optional.of("도축승급"), LicenseNotebookCommand.promoteCommand("skinning"));
        assertEquals(Optional.of("목공 승급"), LicenseNotebookCommand.promoteCommand("목공"));
        assertEquals(Optional.of("제련 승급"), LicenseNotebookCommand.promoteCommand("SMELTING"));
        assertEquals(Optional.of("절도 승급"), LicenseNotebookCommand.promoteCommand("theft"));
        assertEquals(Optional.of("감정 승급"), LicenseNotebookCommand.promoteCommand("감정"));
        assertEquals(Optional.of("재활용 승급"), LicenseNotebookCommand.promoteCommand("recycling"));
        assertEquals(Optional.empty(), LicenseNotebookCommand.promoteCommand("경찰"), "직업이 아님");
        assertEquals(12, LicenseNotebookCommand.JOBS.size(), "생활 5 + 전문 7");
        for (var job : LicenseNotebookCommand.JOBS) {
            assertEquals(true, LicenseNotebookCommand.promoteCommand(job).isPresent(), job);
        }
    }
}
