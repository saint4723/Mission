plugins { application }

// JavaFX는 OS별 네이티브 jar가 따로 있어 실행하는 OS에 맞는 것을 고른다
val javafxVersion = "25.0.5"
val os = System.getProperty("os.name").lowercase()
val arch = System.getProperty("os.arch").lowercase()
val javafxPlatform = when {
    os.contains("win") -> "win"
    os.contains("mac") -> if (arch == "aarch64") "mac-aarch64" else "mac"
    else -> if (arch == "aarch64") "linux-aarch64" else "linux"
}

dependencies {
    implementation(project(":mission-core"))
    implementation(project(":scenario-ai"))
    for (m in listOf("base", "graphics", "controls")) {
        implementation("org.openjfx:javafx-$m:$javafxVersion:$javafxPlatform")
    }
}

application {
    mainClass = "io.github.saint4723.mission.editor.Launcher"
    applicationName = "scenario-editor"
    applicationDefaultJvmArgs = listOf("-Dfile.encoding=UTF-8", "--enable-native-access=ALL-UNNAMED")
}

tasks.named<JavaExec>("run") {
    // 저장소 폴더를 기본으로 연다 (scenario-editor의 상위 폴더 = Mission)
    args(rootProject.projectDir.parentFile.absolutePath)
}
