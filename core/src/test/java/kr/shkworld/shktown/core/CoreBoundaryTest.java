package kr.shkworld.shktown.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Core는 JDK만 쓰는 도메인 규칙이다. 외부 라이브러리 import는 의존성이 없어 컴파일 단계에서 막히고,
 * JDK 안의 DB·파일 API는 이 테스트가 막는다. DB·파일 I/O는 plugin 모듈의 persistence에 둔다.
 */
class CoreBoundaryTest {
    private static final Pattern FORBIDDEN = Pattern.compile(
            "^import\\s+(static\\s+)?(java\\.sql\\.|javax\\.sql\\.|java\\.nio\\.file\\.|java\\.io\\.File)",
            Pattern.MULTILINE);

    @Test
    void coreSourcesDoNotUseDatabaseOrFileApis() throws IOException {
        Path sources = Path.of("src/main/java");
        assertTrue(Files.isDirectory(sources), "core 소스 디렉터리를 찾지 못했다: " + sources.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        try (var files = Files.walk(sources)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var matcher = FORBIDDEN.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    violations.add(sources.relativize(file) + ": " + matcher.group());
                }
            }
        }
        assertEquals(List.of(), violations);
    }
}
