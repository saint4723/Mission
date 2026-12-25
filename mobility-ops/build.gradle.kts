// 통합 운영 플랫폼 서버 (JDK 25, Spring Boot)
plugins {
    java
    eclipse
    id("org.springframework.boot") version "4.2.1"
}

group = "io.github.saint4723"
version = "0.1.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

repositories { mavenCentral() }

// 임무 정의 파일을 읽고 검증하는 mission-core는 서비스 에디터와 같은 소스를 쓴다.
// 하위 프로젝트로 넣으면 Eclipse에서 scenario-editor의 mission-core와 이름이 부딪치고, 바깥 소스 폴더를 그대로 연결하면
// 저장소 폴더를 Eclipse 작업 공간으로 쓸 때 연결한 폴더가 비어 보인다. 그래서 빌드할 때마다 build 폴더로 베껴 쓴다.
val missionCore = tasks.register<Sync>("copyMissionCore") {
    from("../scenario-editor/mission-core/src/main/java")
    into(layout.buildDirectory.dir("mission-core"))
}
sourceSets.main { java.srcDir(missionCore) }
eclipse { synchronizationTasks(missionCore) } // Refresh Gradle Project를 누르면 먼저 베낀다

dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    implementation("org.postgresql:postgresql")
    runtimeOnly("org.webjars.npm:leaflet:1.9.4")
    runtimeOnly("org.webjars.npm:qrcode-generator:1.5.2") // 고객 화면의 QR코드

    // 내장 PostgreSQL: DB를 따로 설치하지 않아도 실행된다
    implementation(platform("io.zonky.test.postgres:embedded-postgres-binaries-bom:18.7.0"))
    implementation("io.zonky.test:embedded-postgres:2.2.3")

    // mission-core가 쓰는 라이브러리 (scenario-editor/mission-core/build.gradle.kts와 맞춘다)
    implementation("org.yaml:snakeyaml")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.20.1")
    implementation("com.networknt:json-schema-validator:1.5.9")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-parameters")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } // 자동 검사 기록만 보고 원인을 알 수 있게
    systemProperty("mission.repo", projectDir.parentFile.absolutePath)
    // -PtestDb=jdbc:postgresql://... 로 이미 있는 DB를 쓸 수 있다 (없으면 내장 PostgreSQL)
    // 이때는 시험마다 새 데이터베이스를 만들므로 셋으로 나누어 함께 돌린다
    findProperty("testDb")?.let {
        systemProperty("test.db", it)
        maxParallelForks = 3
    }
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    args("--mobility.repo=" + projectDir.parentFile.absolutePath)
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") { archiveFileName = "mobility-ops.jar" }
