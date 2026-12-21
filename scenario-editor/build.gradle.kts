// PBV·DRT·배송로봇 서비스 에디터 (JDK 25)
// mission-core: 임무 정의 파일 읽기·쓰기·검증 (플랫폼에서도 재사용)
// scenario-ai : 서술 → PBV 노선형 초안 생성 (Claude API)
// server      : Spring Boot 로컬 서버. 웹 화면(web/)을 띄우고 저장소 폴더 저장과 서술 생성을 맡는다

subprojects {
    apply(plugin = "java")

    group = "io.github.saint4723"
    version = "0.1.0"

    repositories { mavenCentral() }

    extensions.configure<JavaPluginExtension> {
        toolchain { languageVersion = JavaLanguageVersion.of(25) }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = 25
    }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:5.13.4"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // 테스트는 저장소의 실제 파일(templates/, routes/, examples/, spec/schema/)로 검증한다
        // -PmissionRepo=<폴더>로 다른 저장소 사본을 지정할 수 있다
        systemProperty("mission.repo", rootProject.findProperty("missionRepo") ?: rootProject.projectDir.parentFile.absolutePath)
    }
}
