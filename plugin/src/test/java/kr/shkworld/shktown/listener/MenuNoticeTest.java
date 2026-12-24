package kr.shkworld.shktown.listener;

import kr.shkworld.shktown.core.workbench.BenchArt;
import kr.shkworld.shktown.core.workbench.BenchSlots;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MenuNoticeTest {
    @Test
    void splitsAtSentencesFirst() {
        assertEquals(List.of("인벤토리에 공간이 부족합니다.", "비운 뒤 다시 시도해 주세요.", "선물은 그대로 남아 있습니다."),
                MenuNotice.pages("인벤토리에 공간이 부족합니다. 비운 뒤 다시 시도해 주세요. 선물은 그대로 남아 있습니다."));
        assertEquals(List.of("완료했습니다. 고맙습니다."), MenuNotice.pages("완료했습니다. 고맙습니다."), "짧은 문장은 함께");
        assertEquals(List.of(), MenuNotice.pages("  "));
    }

    @Test
    void longSentencesAndWordsKeepEveryLetter() {
        for (var text : List.of("결제 확인 기능을 쓸 수 없어 지금은 구매할 수 없습니다. 돈은 빠지지 않았습니다.",
                "가나다라마바사아자차카타파하가나다라마바사아자차카타파하 끝")) {
            var pages = MenuNotice.pages(text);
            assertTrue(pages.stream().allMatch(page -> MenuNotice.width(page) <= MenuNotice.TITLE_WIDTH), pages::toString);
            assertEquals(text.replace(" ", ""), String.join("", pages).replace(" ", ""), "잘린 글자가 없다");
        }
    }

    @Test
    void keepsTheBackgroundPictureOfATitle() {
        var bench = "§f" + BenchArt.title(BenchSlots.plan(BenchSlots.Kind.ASSEMBLY, 2, false), List.of(), 3, List.of());
        assertEquals(bench, MenuNotice.picture(bench + "§8재료가 부족해 멈췄습니다."), "막대까지 남는다");
        var box = "§f<shift:-8><image:shktown:gui/loot_box><shift:-169>";
        assertEquals(box, MenuNotice.picture(box + "§x§2§F§4§F§9§4상자에서 나온 물품"));
        assertEquals("", MenuNotice.picture("§8선물함 <1쪽>"), "그림이 없는 제목");
    }
}
