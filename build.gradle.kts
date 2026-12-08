// 공통 설정만 둔다. 모듈별 의존성은 core/, plugin/의 build.gradle.kts에 있다.
subprojects {
    apply(plugin = "java")

    group = "kr.shkworld"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(25))
        }
    }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:6.1.3"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.jupiter:junit-jupiter-engine")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }
}
