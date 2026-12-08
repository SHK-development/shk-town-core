plugins {
    id("java")
}

// 샌드박스 서버 폴더 (purpur jar, libraries, plugins/*.jar). 외부 jar는 커밋하지 않고 실행 인자로 받는다.
val serverDir: String = providers.gradleProperty("rt.serverDir").orNull
    ?: error("-Prt.serverDir=<샌드박스 server 폴더>가 필요합니다")

tasks.withType<JavaCompile> {
    options.release = 25
    options.encoding = "UTF-8"
}

dependencies {
    compileOnly(fileTree("$serverDir/libraries") { include("**/*.jar") })
    compileOnly(fileTree("$serverDir/versions") { include("26.3/*.jar") })
    compileOnly(fileTree("$serverDir/plugins") { include("*.jar"); exclude("RuntimeProbe*.jar") })
    // 낚시·농사 단계 전용 플러그인 (실행기가 해당 단계에서만 plugins로 복사한다)
    compileOnly(fileTree("$serverDir/plugins-extra") { include("*.jar") })
}

tasks.jar {
    archiveFileName = "RuntimeProbe.jar"
}
