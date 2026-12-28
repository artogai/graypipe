plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ksp) apply false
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

val extendedLive = providers.gradleProperty("extendedLive").isPresent

tasks.register<Test>("liveTest") {
    group = "verification"
    description = "Run the explicit YouTube smoke checks. Add -PextendedLive for alternate sources."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    maxParallelForks = 1
    forkEvery = 0
    systemProperty("junit.jupiter.execution.parallel.enabled", "false")
    useJUnitPlatform {
        includeTags("live")
        if (!extendedLive) excludeTags("extended")
    }
    systemProperty("graypipe.live", "true")
    providers.gradleProperty("broadcastId").orNull?.let { systemProperty("graypipe.broadcast", it) }
    outputs.upToDateWhen { false }
    testLogging {
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = false
    }
}

// Explicit network diagnostic. Never wired to test, check or the Android artifact.
tasks.register<JavaExec>("diagnose") {
    group = "verification"
    description = "Decode a public YouTube video or broadcast and verify seeks."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.artogai.graypipe.youtube.DiagnoseKt")
    args(listOf("video", "profile", "seconds").map { providers.gradleProperty(it).orNull.orEmpty() })
}
