import com.github.gradle.node.npm.task.NpmTask

plugins {
    id("org.springframework.boot") version "4.2.1"
    id("com.github.node-gradle.node") version "7.1.0"
}

dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation(project(":scenario-ai"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

// 웹 화면(../web)을 빌드해 jar의 static/에 넣는다. Node가 없어도 되도록 Gradle이 Node를 내려받는다.
node {
    download = true
    version = "22.12.0"
    nodeProjectDir = file("../web")
}
val buildWeb by tasks.registering(NpmTask::class) {
    dependsOn(tasks.named("npmInstall"))
    args = listOf("run", "build")
    inputs.dir("../web/src")
    inputs.files(fileTree("../../YAML/road-network"), fileTree("../../road-network")) // 둘 중 하나만 있어도 된다
    inputs.files("../web/index.html", "../web/vite.config.js", "../web/package.json")
    outputs.dir("../web/dist")
}
tasks.named<ProcessResources>("processResources") {
    from(buildWeb) { into("static") }
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    // 저장소 폴더를 기본으로 연다 (scenario-editor의 상위 폴더 = Mission)
    args("--editor.repo=" + rootProject.projectDir.parentFile.absolutePath)
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName = "service-editor.jar"
}
