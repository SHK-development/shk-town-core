package kr.shkworld.shktown.core.equipment;

import kr.shkworld.shktown.core.equipment.AppearanceRules.Piece;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AppearanceRulesTest {
    private static final Piece<String> SHIRT = piece("셔츠", EquipSlot.TOP);
    private static final Piece<String> COAT = new Piece<>("코트", Set.of(EquipSlot.OUTER), true);
    private static final Piece<String> VEST = piece("조끼", EquipSlot.OUTER);
    private static final Piece<String> MASK = piece("가면", EquipSlot.EYES, EquipSlot.NOSE, EquipSlot.MOUTH);
    private static final Piece<String> GLASSES = piece("안경", EquipSlot.EYES);
    private static final Piece<String> NECKLACE = piece("목걸이", EquipSlot.NECK);

    private static Piece<String> piece(String name, EquipSlot... slots) {
        return new Piece<>(name, Set.of(slots), false);
    }

    private static Set<String> visible(List<Piece<String>> worn, List<Piece<String>> looks, Set<EquipSlot> hidden, boolean onDuty) {
        return AppearanceRules.visible(worn, looks, hidden, onDuty).stream().map(Piece::item).collect(Collectors.toSet());
    }

    @Test
    void lookReplacesOnlyTheSamePartsAndNecklacesAreNeverShown() {
        assertEquals(Set.of("안경", "셔츠"), visible(List.of(MASK, SHIRT, NECKLACE), List.of(GLASSES), Set.of(), false));
        assertEquals(Set.of("방탄복"), visible(List.of(piece("방탄복", EquipSlot.VEST)), List.of(), Set.of(), false), "외형 칸은 없어도 보인다");
    }

    @Test
    void hidingOnePartHidesTheWholePiece() {
        assertEquals(Set.of("셔츠"), visible(List.of(MASK, SHIRT), List.of(), Set.of(EquipSlot.MOUTH), false));
        assertEquals(Set.of(), visible(List.of(MASK), List.of(GLASSES), Set.of(EquipSlot.EYES), false), "숨긴 부위는 외형도 보이지 않는다");
    }

    @Test
    void someOuterwearCoversTheTop() {
        assertEquals(Set.of("코트"), visible(List.of(SHIRT, COAT), List.of(), Set.of(), false));
        assertEquals(Set.of("셔츠", "조끼"), visible(List.of(SHIRT, VEST), List.of(), Set.of(), false));
        assertEquals(Set.of("셔츠"), visible(List.of(SHIRT, COAT), List.of(), Set.of(EquipSlot.OUTER), false));
    }

    @Test
    void onDutyShowsWhatIsReallyWorn() {
        assertEquals(Set.of("가면", "조끼"), visible(List.of(MASK, VEST), List.of(GLASSES, COAT), Set.of(EquipSlot.OUTER), true));
    }
}
