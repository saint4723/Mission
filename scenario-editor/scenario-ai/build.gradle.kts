plugins { `java-library` }

dependencies {
    api(project(":mission-core"))
    implementation("com.anthropic:anthropic-java:3.25.0")
}
