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

// Compose lives in `compose/`, while CMake and generated PSD fixtures are rooted at the
// repository level. Keep JNI tests and process smokes aligned with the Windows workflow paths.
val repositoryRoot = rootProject.projectDir.parentFile

tasks.withType<JavaExec>().configureEach {
    val nativeDir = repositoryRoot.resolve("out/native/Release")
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
    args("--psd-smoke", "--psd=${repositoryRoot.resolve("fixtures/psd/stress-60.psd").absolutePath}")
}

// Native integration tests use the same local DLL search path as desktop:run.
tasks.withType<Test>().configureEach {
    testLogging { events("passed", "skipped", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    val nativeDir = repositoryRoot.resolve("out/native/Release")
    systemProperty("vibetoon.native.dir", nativeDir.absolutePath)
    systemProperty("vibetoon.fixture.dir", repositoryRoot.resolve("fixtures/psd").absolutePath)
    if (System.getProperty("os.name").startsWith("Windows")) {
        environment("PATH", "${nativeDir.absolutePath};${System.getenv("PATH") ?: ""}")
    }
}

// Separate read-only flat preview smoke; does not test physical display or stylus.
tasks.register<JavaExec>("flatPsdPreviewSmoke") {
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.vibetoon.desktop.MainKt")
    args("--flat-preview-smoke", "--psd=${repositoryRoot.resolve("fixtures/psd/flat-composite.psd").absolutePath}")
}
