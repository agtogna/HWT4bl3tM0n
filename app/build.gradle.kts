import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val appVersionName = "1.0"

android {
    namespace = "tech.gdservices.hwt4bl3tm0n"
    compileSdk = 35
    defaultConfig {
        applicationId = "tech.gdservices.hwt4bl3tm0n"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = appVersionName
        resourceConfigurations += "en" // the Material/AndroidX strings of other languages are never shown
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug") // local use only: installable without a keystore
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Release only: no Intrinsics null checks on parameters and calls (the app has no public API), they cost in the per-sample draw loops.
tasks.withType<KotlinCompile>().configureEach {
    if (name.contains("Release")) compilerOptions.freeCompilerArgs.addAll("-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions")
}

// Copy the debug APK under the project name after assembly; the original stays so installDebug still finds it.
tasks.matching { it.name == "assembleDebug" }.configureEach {
    doLast {
        val apkDir = layout.buildDirectory.dir("outputs/apk/debug").get().asFile
        File(apkDir, "app-debug.apk").copyTo(File(apkDir, "hwt4bl3tm0n-$appVersionName.apk"), overwrite = true)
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
