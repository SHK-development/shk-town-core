package kr.shkworld.shktown.service.settings;

import kr.shkworld.shktown.core.common.FontChoices;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 설정의 메뉴 기본 이름이 Glyphwork 메뉴 파일로 있는지 확인 (L4 D1: ui.license-menu가 없는 메뉴를 가리켰다). */
class PlayerFontMenuFilesTest {
    private static final FontChoices CHOICES = new FontChoices(List.of("vanilla", "galmuri"), "vanilla");

    @TempDir
    Path menus;

    @Test
    void 글꼴별_메뉴가_모두_있으면_빈_목록() throws IOException {
        Files.writeString(menus.resolve("shk-phone-notebook.yml"), "");
        Files.writeString(menus.resolve("shk-phone-notebook-galmuri.yml"), "");
        assertEquals(List.of(), PlayerFont.missingMenuFiles(menus, CHOICES, "shk-phone-notebook"));
    }

    @Test
    void 없는_글꼴_변형만_돌려준다() throws IOException {
        Files.writeString(menus.resolve("shk-phone-notebook.yml"), "");
        assertEquals(List.of("shk-phone-notebook-galmuri"), PlayerFont.missingMenuFiles(menus, CHOICES, "shk-phone-notebook"));
        assertEquals(List.of("license_notebook", "license_notebook-galmuri"),
                PlayerFont.missingMenuFiles(menus, CHOICES, "license_notebook"));
    }

    @Test
    void 메뉴_이름_형식이_아니면_그_이름을_돌려준다() {
        assertEquals(List.of("Notebook"), PlayerFont.missingMenuFiles(menus, CHOICES, "Notebook"));
    }
}
