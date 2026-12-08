rootProject.name = "shk-town"

// core: JDK만 쓰는 도메인 규칙. plugin: Paper·DB·파일·외부 플러그인 연동. 배포는 plugin의 단일 JAR.
include("core", "plugin")
