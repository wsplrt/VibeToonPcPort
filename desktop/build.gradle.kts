plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

dependencies {
    implementation(project(":domain"))
    implementation(compose.desktop.currentOs)
    implementation("org.jcodec:jcodec:0.2.3")
    testImplementation(kotlin("test"))
}
kotlin { jvmToolchain(17) }
compose.desktop { application {
    mainClass = "com.vibetoon.desktop.MainKt"
    nativeDistributions {
        packageName = "VibeToonPreview"
        packageVersion = "0.1.0"
        includeAllModules = true
        windows {
            console = true
            iconFile.set(project.file("src/main/resources/icons/vibetoon_icon.ico"))
        }
        appResourcesRootDir.set(project.layout.buildDirectory.dir("package-resources"))
    }
} }

tasks.withType<JavaExec>().configureEach {
    val nativeDir = rootProject.layout.projectDirectory.dir("out/native/Release").asFile
    systemProperty("vibetoon.native.dir", nativeDir.absolutePath)
    if (System.getProperty("os.name").startsWith("Windows")) {
        environment("PATH", "${nativeDir.absolutePath};${System.getenv("PATH") ?: ""}")
    }
}

// Automated process smoke; no claim of visual or physical-DPI verification.
listOf("triangle", "renderer").forEach { mode ->
    tasks.register<JavaExec>("${mode}ComposeSmoke") {
        dependsOn(tasks.named("classes"))
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set("com.vibetoon.desktop.MainKt")
        args("--${mode}-smoke")
    }
}

tasks.register<JavaExec>("psdComposeSmoke") {
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.vibetoon.desktop.MainKt")
    args("--psd-smoke", "--psd=${rootProject.layout.projectDirectory.file("fixtures/psd/stress-60.psd").asFile.absolutePath}")
}

// Native integration tests use the same local DLL search path as desktop:run.
tasks.withType<Test>().configureEach {
    testLogging { events("passed", "skipped", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    val nativeDir = rootProject.layout.projectDirectory.dir("out/native/Release").asFile
    systemProperty("vibetoon.native.dir", nativeDir.absolutePath)
    systemProperty("vibetoon.fixture.dir", rootProject.layout.projectDirectory.dir("fixtures/psd").asFile.absolutePath)
    if (System.getProperty("os.name").startsWith("Windows")) {
        environment("PATH", "${nativeDir.absolutePath};${System.getenv("PATH") ?: ""}")
    }
}

// Separate read-only flat preview smoke; does not test physical display or stylus.
tasks.register<JavaExec>("flatPsdPreviewSmoke") {
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.vibetoon.desktop.MainKt")
    args("--flat-preview-smoke", "--psd=${rootProject.layout.projectDirectory.file("fixtures/psd/flat-composite.psd").asFile.absolutePath}")
}
