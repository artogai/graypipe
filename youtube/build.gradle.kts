plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":core"))
    implementation(libs.innertubex)
    implementation(libs.ktor.okhttp)
    implementation(libs.ktor.negotiation)
    implementation(libs.ktor.json)
    implementation(libs.coroutines)
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform { excludeTags("live") }
}

tasks.register<Test>("liveTest") {
    group = "verification"
    description = "Check both media tracks against YouTube explicitly."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("live") }
    systemProperty("graypipe.live", "true")
    providers.gradleProperty("broadcastId").orNull?.let { systemProperty("graypipe.broadcast", it) }
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}

// Explicit network diagnostic. Never wired to test, check or the Android artifact.
tasks.register<JavaExec>("diagnose") {
    group = "verification"
    description = "Decode a public YouTube video or broadcast and verify seeks."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.artogai.graypipe.youtube.DiagnoseKt")
    args(listOf("video", "profile", "seconds").map { providers.gradleProperty(it).orNull.orEmpty() })
}
