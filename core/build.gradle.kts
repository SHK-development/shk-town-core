// Core는 JDK만 쓴다. main 의존성을 추가하지 않는다 (Bukkit·외부 플러그인 import는 컴파일 단계에서 막힌다).
// JDK 안의 DB·파일 API 사용은 CoreBoundaryTest가 막는다.
plugins {
    `java-library`
}

tasks.test {
    useJUnitPlatform()
}
