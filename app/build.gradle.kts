import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// The release key stays outside the repository. GRAYPIPE_SIGNING names a properties file with
// storeFile, storePassword, keyAlias and keyPassword; by default ~/.config/graypipe/release.properties.
val signing = Properties().apply {
    val path = providers.environmentVariable("GRAYPIPE_SIGNING").orNull
        ?: "${System.getProperty("user.home")}/.config/graypipe/release.properties"
    providers.fileContents(layout.projectDirectory.file(path)).asText.orNull?.let { load(it.reader()) }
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
        versionCode = 2
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    for (variant in listOf("debug", "release")) {
        sourceSets.getByName(variant).kotlin.directories.add("src/online/kotlin")
    }
    signingConfigs {
        if (!signing.isEmpty) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    testBuildType = "ui"
    buildTypes {
        // A separate app beside the release, with its own data, so testing never touches daily use.
        getByName("debug") {
            applicationIdSuffix = ".debug"
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            // Bundled SQLite is over 1 MB per processor type. The other builds keep all of them for the emulator.
            ndk { abiFilters += "arm64-v8a" }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the release key, a local build falls back to the debug key and cannot update a released install.
            signingConfig = signingConfigs.getByName(if (signing.isEmpty) "debug" else "release")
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
    // The app is in English. Libraries bring their texts in about 80 languages.
    androidResources { localeFilters += "en" }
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
    implementation(libs.media3.inspector)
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
