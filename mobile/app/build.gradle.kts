plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// CI passes these on release builds (-Pnizkarya.versionCode=… -Pnizkarya.versionName=…)
// so every merge to main ships an auto-incremented version.
val appVersionCode = (project.findProperty("nizkarya.versionCode") as String?)?.toIntOrNull() ?: 1
val appVersionName = (project.findProperty("nizkarya.versionName") as String?) ?: "0.1.0-dev"

android {
    namespace = "com.nizkarya.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nizkarya.app"
        minSdk = 26
        // Play requires 36 for anything submitted since August 2026. It is a
        // statement that the app has been tested against Android 16's
        // behaviour changes, not a floor: minSdk above is what decides which
        // phones can install this, and that has not moved.
        //
        // The one that matters here is edge-to-edge, which 35 began enforcing
        // and 36 removed the opt-out for. MainActivity already calls
        // enableEdgeToEdge, the shell's Scaffold passes its top inset down,
        // and every screen and sheet that reaches the bottom of the window
        // applies navigationBarsPadding, so there should be nothing left
        // drawing under a system bar. "Should" is doing real work in that
        // sentence: it wants looking at on a device with gesture navigation
        // and again with three-button.
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        // Committed debug-distribution keystore: every APK (local or CI) is
        // signed with the same key so installs upgrade cleanly across builds.
        // This key is for debug distribution only. A Play Store release would
        // use a separate private key.
        create("shared") {
            storeFile = rootProject.file("keystore/nizkarya-debug.keystore")
            storePassword = "nizkarya"
            keyAlias = "nizkarya"
            keyPassword = "nizkarya"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.auth)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}

// google-services.json is developer-provided (see mobile/README.md) and kept
// out of git; CI injects it from a secret when configured. Apply the plugin
// only when the file exists so the project always compiles.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}
