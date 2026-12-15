import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val appVersionName = "1.1"

android {
    namespace = "tech.gdservices.hwt4bl3tm0n"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "tech.gdservices.hwt4bl3tm0n"
        minSdk = 24
        targetSdk = 34
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1 // CI: the run number only grows, so every release can update the last
        versionName = appVersionName
        resourceConfigurations += "en" // the Material/AndroidX strings of other languages are never shown
    }
    // The release workflow passes the keystore through the environment; nothing secret lives in the repo.
    val releaseKeystore = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (releaseKeystore != null) create("release") {
            storeFile = file(releaseKeystore)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Without a keystore (local builds, ordinary CI runs) the debug key: installable, but not for distribution.
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Release only: no Intrinsics null checks on parameters and calls (the app has no public API), they cost in the per-sample draw loops.
tasks.withType<KotlinCompile>().configureEach {
    if (name.contains("Release")) compilerOptions.freeCompilerArgs.addAll("-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions")
}

// Copy the debug APK under the project name after assembly; the original stays so installDebug still finds it.
// The values are taken at configuration time: the configuration cache cannot serialise a Project or the script inside doLast.
tasks.matching { it.name == "assembleDebug" }.configureEach {
    val apkDir = layout.buildDirectory.dir("outputs/apk/debug")
    val copyName = "hwt4bl3tm0n-$appVersionName.apk"
    doLast {
        val dir = apkDir.get().asFile
        File(dir, "app-debug.apk").copyTo(File(dir, copyName), overwrite = true)
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines)
    testImplementation(libs.junit)
}
