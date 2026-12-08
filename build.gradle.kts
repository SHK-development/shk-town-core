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
    // 공개 저장소가 없어 로컬 jar를 쓴다 (git 제외). shk-town-shop-stock/libs와 같은 파일
    // (sha1 7c11b9779cdf93ce4860c4870efc7009678f4b99). 상점 보호는 이 버전에서만 켜진다 (market.md 4.4).
    compileOnly(files("libs/UltimateShop-5.2.1.jar"))
    // 서버에 설치된 2.3.28은 공개 저장소에 없다(2.3.29만 있음). 서버 jar를 복사해 쓴다 (git 제외,
    // sha1 9544b1c7ee9f1899fe9912d0af4b60fc9f21e201). 낚시 이벤트 연동만 쓴다 (fishing.md).
    compileOnly(files("libs/CustomFishing-2.3.28.jar"))
    // 서버에 설치된 CustomCrops 3.6.58 jar를 복사해 쓴다 (git 제외, sha1 cb038177997b8d7cf96e93cfa138c028e9622b48).
    // 심기·수확 이벤트와 작물 단계 API만 쓴다 (farming.md).
    compileOnly(files("libs/CustomCrops-3.6.58.jar"))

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
