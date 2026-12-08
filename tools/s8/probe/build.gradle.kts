plugins {
    id("java")
}

// 샌드박스 서버 폴더 (purpur jar, libraries, plugins/*.jar). 외부 jar는 커밋하지 않고 실행 인자로 받는다.
val serverDir: String = providers.gradleProperty("s8.serverDir").orNull
    ?: error("-Ps8.serverDir=<샌드박스 server 폴더>가 필요합니다")

tasks.withType<JavaCompile> {
    options.release = 25
    options.encoding = "UTF-8"
}

dependencies {
    compileOnly(fileTree("$serverDir/libraries") { include("**/*.jar") })
    compileOnly(fileTree("$serverDir/versions") { include("26.3/*.jar") })
    compileOnly(fileTree("$serverDir/plugins") { include("*.jar"); exclude("S8Probe*.jar") })
}

tasks.jar {
    archiveFileName = "S8Probe.jar"
}
