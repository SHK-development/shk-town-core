import java.time.Duration

// Core는 JDK만 쓴다. main 의존성을 추가하지 않는다 (Bukkit·외부 플러그인 import는 컴파일 단계에서 막힌다).
// JDK 안의 DB·파일 API 사용은 CoreBoundaryTest가 막는다.
plugins {
    `java-library`
}

// 시간 상한: plugin/build.gradle.kts tasks.test와 같은 기준
tasks.test {
    useJUnitPlatform()
    timeout.set(Duration.ofMinutes(10))
    systemProperty("junit.jupiter.execution.timeout.default", "2m")
}
