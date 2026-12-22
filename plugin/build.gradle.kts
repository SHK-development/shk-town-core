import java.time.Duration

plugins {
    java
}

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")
    exclusiveContent {
        forRepository { maven("https://repo.momirealms.net/releases/") }
        filter { includeGroup("net.momirealms") }
    }
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") }
        filter { includeGroup("maven.modrinth") }
    }
    exclusiveContent {
        forRepository { maven("https://mvn.lumine.io/repository/maven-public/") }
        filter { includeGroup("io.lumine"); includeGroup("com.ticxo.modelengine") }
    }
    exclusiveContent {
        forRepository { maven("https://repo.citizensnpcs.co/") }
        filter { includeGroup("net.citizensnpcs") }
    }
}

dependencies {
    implementation(project(":core"))

    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
    compileOnly("com.zaxxer:HikariCP:7.1.0")
    compileOnly("net.momirealms:craft-engine-bukkit:26.11")
    compileOnly("net.momirealms:craft-engine-core:26.11")
    compileOnly("maven.modrinth:vaultunlocked:2.20.3") { isTransitive = false }
    // 서버 jar(meoweco-paper-26.11.0.jar)와 sha1 동일 확인. 영수증 동작은 이 버전 기준으로 검증됨.
    compileOnly("maven.modrinth:meoweco:26.11.0") { isTransitive = false }
    // 공개 저장소가 없어 서버 설치본 jar를 복사해 쓴다 (git 제외, sha1 bceb76111aec74574c433fa50af12124a3bbaadd).
    // 상점 보호는 이 버전에서만 켜진다 (market.md 4.4). libs의 jar는 모두 tools/copy-libs.ps1로 채운다.
    compileOnly(rootProject.files("libs/UltimateShop-5.4.0.jar"))
    // 서버에 설치된 2.3.28은 공개 저장소에 없다(2.3.29만 있음). 서버 jar를 복사해 쓴다 (git 제외,
    // sha1 9544b1c7ee9f1899fe9912d0af4b60fc9f21e201). 낚시 이벤트 연동만 쓴다 (fishing.md).
    compileOnly(rootProject.files("libs/CustomFishing-2.3.28.jar"))
    // 서버에 설치된 CustomCrops 3.6.58 jar를 복사해 쓴다 (git 제외, sha1 cb038177997b8d7cf96e93cfa138c028e9622b48).
    // 심기·수확 이벤트와 작물 단계 API만 쓴다 (farming.md).
    compileOnly(rootProject.files("libs/CustomCrops-3.6.58.jar"))
    // 서버 MythicMobsPremium 5.14.0과 같은 버전의 공개 API. 도축 동물 생성만 쓴다 (slaughter.md, 생성한 몹을 정확히 식별).
    compileOnly("io.lumine:Mythic-Dist:5.14.0") { isTransitive = false }
    // 서버 ModelEngine R4.1.1과 같은 버전. 자원 노드 모델 복구만 쓴다 (NodeModelRepair).
    compileOnly("com.ticxo.modelengine:ModelEngine:R4.1.1") { isTransitive = false }
    // 서버 Citizens 2.0.44와 같은 줄의 공개 API (citizens-main jar에 api 패키지가 들어 있다). 위치 레지스트리의
    // NPC 위치 점검(읽기 전용)만 쓴다 (locations.md LOC-REQ-007). 스냅샷 저장소라 같은 버전이어도 빌드 번호가 바뀔 수 있다.
    compileOnly("net.citizensnpcs:citizens-main:2.0.44-SNAPSHOT") { isTransitive = false }
    // 서버에 설치된 PlaceholderAPI 2.12.3 jar를 복사해 쓴다 (git 제외, sha1 c8ff2d014f159757b0c978a2f49ba7e56c5df467).
    // 직업 경험치 HUD의 `%shktown_xp_*%` 확장만 쓴다 (JobXpPlaceholders).
    compileOnly(rootProject.files("libs/PlaceholderAPI-2.12.3.jar"))
    // 공개 저장소 미확인이라 로컬 jar를 쓴다 (git 제외, Modrinth 공식 파일)
    compileOnly(rootProject.files("libs/AxTrade-1.28.2.jar"))
    // 서버에 설치된 Maintenance 5.1.1 jar를 복사해 쓴다 (git 제외, sha1 02bf3d424296e1882cd57d74e564a3cd66d91510).
    // 점검 상태 읽기·끄기 API만 쓴다 (operations.md 8.1, MaintenanceBridge).
    compileOnly(rootProject.files("libs/Maintenance-Paper-5.1.1.jar"))
    // 서버에 설치된 Glyphwork 1.5.0 jar를 복사해 쓴다 (git 제외, sha1 8235e37b7cec6063c6ecf047446f45dae2ef3e49).
    // 등록 좌표로 그리는 택시 약도 화면(TaxiMapScreen)만 쓴다. 나머지 화면은 서버의 메뉴 파일이다.
    compileOnly(rootProject.files("libs/Glyphwork-1.5.0.jar"))

    testImplementation("com.h2database:h2:2.5.250")
    // 운영과 같은 연결 풀로 "작업 하나 = 연결 하나" 계약을 확인한다 (PlayerTasksTest, 풀 크기 1)
    testImplementation("com.zaxxer:HikariCP:7.1.0")
    testImplementation(rootProject.files("libs/UltimateShop-5.4.0.jar"))
    testImplementation("io.papermc.paper:paper-api:26.3.build.+")
    testImplementation("maven.modrinth:meoweco:26.11.0") { isTransitive = false }
    testImplementation("org.testcontainers:testcontainers-mysql:2.0.5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.5")
    testImplementation("com.mysql:mysql-connector-j:26.10.0")
}

// 배포 JAR은 하나다: plugin 클래스·리소스 + core 클래스. 런타임 라이브러리(HikariCP, MySQL 드라이버)는
// 이전과 같이 plugin.yml의 libraries로 서버가 내려받는다 (JAR에 넣지 않는다).
tasks.jar {
    archiveBaseName.set("shk-town")
    dependsOn(":core:classes")
    from(project(":core").the<SourceSetContainer>()["main"].output)
}

// 기본 test는 Docker 없이 실행된다. 실제 MySQL 8.4 통합 테스트(@Tag("mysql"))는 mysqlTest로만 실행한다.
// 시간 상한 (PM 2026-12-16: 끝난 테스트가 멈춘 채 방치되는 일 방지). 평소 소요의 2~3배.
// 태스크 상한을 넘으면 Gradle이 테스트 JVM을 끝내고 실패로 보고한다. 메서드 상한은 하나가 걸려도 나머지 결과를 남기게 한다.
tasks.test {
    useJUnitPlatform {
        excludeTags("mysql")
    }
    timeout.set(Duration.ofMinutes(10))
    systemProperty("junit.jupiter.execution.timeout.default", "2m")
}

tasks.register<Test>("mysqlTest") {
    description = "Testcontainers MySQL 8.4 통합 테스트 (Docker 필요)"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("mysql")
    }
    // 평소 약 2분. 컨테이너 기동(이미지가 없으면 내려받기)이 @BeforeAll에 들어가 메서드 상한을 넉넉히 둔다.
    timeout.set(Duration.ofMinutes(15))
    systemProperty("junit.jupiter.execution.timeout.default", "5m")
    shouldRunAfter(tasks.test)
}
