// 3D 관제: 플랫폼 서버(mobility-ops)의 운행을 3D 지도로 보는 작은 앱 (JDK 25, 프레임워크 없음)
plugins {
    java
    eclipse
    application
}

group = "io.github.saint4723"
version = "0.1.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

repositories { mavenCentral() }

dependencies {
    // 3D 지도 라이브러리. 브라우저가 쓰는 파일만 필요하므로 딸린 것은 받지 않는다
    runtimeOnly("org.webjars.npm:maplibre-gl:6.21.0") { isTransitive = false }

    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application { mainClass = "io.github.saint4723.ops3d.Ops3d" }

tasks.processResources {
    from("city") { into("data/city") }
    // 차량이 길을 따라 움직이게 플랫폼 서버와 같은 길망을 쓴다
    from(if (file("../YAML/road-network").isDirectory) "../YAML/road-network" else "../road-network") { into("data/roads") }
}

tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }

tasks.test { useJUnitPlatform() }
