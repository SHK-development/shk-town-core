package kr.shkworld.shktown.command;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CommandTabs가 "직접 등록한다"고 적어 둔 명령({@link CommandTabs#EXTERNALLY_REGISTERED})이 실제로 TabCompleter를 등록하는지 본다.
 * {@code CommandDeclarationsTest}는 선언된 명령 = CommandTabs 목록 + 직접 등록 목록임을 확인하지만, 직접 등록 쪽이 정말
 * setTabCompleter를 부르는지는 보지 못한다 (등록이 빠지면 서버가 접속자 이름을 후보로 보여 준다).
 * 서버 없이 소스에서 확인하는 정적 검사다: 명령 이름 문자열과 setTabCompleter 호출이 같은 소스 파일에 있어야 한다.
 */
class ExternalTabCompleterRegistrationTest {
    @Test
    void everyExternallyRegisteredCommandHasASourceFileThatNamesItAndSetsATabCompleter() throws IOException {
        var sources = new java.util.ArrayList<String>();
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                sources.add(Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        var missing = new TreeSet<String>();
        for (var name : CommandTabs.EXTERNALLY_REGISTERED) {
            boolean registered = sources.stream().anyMatch(source ->
                    source.contains("\"" + name + "\"") && source.contains("setTabCompleter"));
            if (!registered) {
                missing.add(name);
            }
        }
        assertTrue(missing.isEmpty(), "TabCompleter 등록을 확인할 수 없는 직접 등록 명령: " + missing);
    }
}
