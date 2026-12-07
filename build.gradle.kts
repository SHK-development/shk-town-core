plugins {
    id("java")
}

group = "kr.shkworld"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    exclusiveContent {
        forRepository { maven("https://repo.momirealms.net/releases/") }
        filter { includeGroup("net.momirealms") }
    }
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") }
        filter { includeGroup("maven.modrinth") }
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
    compileOnly("com.zaxxer:HikariCP:7.1.0")
    compileOnly("net.momirealms:craft-engine-bukkit:26.11")
    compileOnly("net.momirealms:craft-engine-core:26.11")
    compileOnly("maven.modrinth:vaultunlocked:2.20.3") { isTransitive = false }
    // 서버 jar(meoweco-paper-26.11.0.jar)와 sha1 동일 확인. 영수증 동작은 이 버전 기준으로 검증됨.
    compileOnly("maven.modrinth:meoweco:26.11.0") { isTransitive = false }

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("com.h2database:h2:2.5.250")
    testImplementation("io.papermc.paper:paper-api:26.3.build.+")
    testImplementation("maven.modrinth:meoweco:26.11.0") { isTransitive = false }
    testImplementation("org.testcontainers:testcontainers-mysql:2.0.5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.5")
    testImplementation("com.mysql:mysql-connector-j:26.10.0")
}

// 기본 test는 Docker 없이 실행된다. 실제 MySQL 8.4 통합 테스트(@Tag("mysql"))는 mysqlTest로만 실행한다.
tasks.test {
    useJUnitPlatform {
        excludeTags("mysql")
    }
}

tasks.register<Test>("mysqlTest") {
    description = "Testcontainers MySQL 8.4 통합 테스트 (Docker 필요)"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("mysql")
    }
    shouldRunAfter(tasks.test)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}
