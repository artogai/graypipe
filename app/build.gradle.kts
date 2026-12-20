plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "io.github.artogai.graypipe"
    buildToolsVersion = "37.0.0"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.artogai.graypipe"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    for (variant in listOf("debug", "release")) {
        sourceSets.getByName(variant).kotlin.directories.add("src/online/kotlin")
    }
    testBuildType = "ui"
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // A personal build installs over debug builds and keeps their data.
            signingConfig = signingConfigs.getByName("debug")
        }
        create("ui") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".uitest"
            matchingFallbacks += "debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

dependencies {
    implementation(project(":core"))
    "uiImplementation"(testFixtures(project(":core")))
    implementation(project(":storage"))
    implementation(project(":youtube"))
    implementation(platform(libs.compose.bom))
    implementation(libs.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.espresso.core)
}

// Select only an emulator. connectedAndroidTest can also install on attached personal devices.
tasks.register<Exec>("uiTest") {
    group = "verification"
    description = "Run offline player and browsing checks on one running Android emulator."
    dependsOn("assembleUi", "assembleUiAndroidTest")
    commandLine("bash", "src/androidTest/run.sh")
}
