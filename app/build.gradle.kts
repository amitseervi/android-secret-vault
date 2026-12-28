import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.pulseRuneCommonAndroidPlugin)
    alias(libs.plugins.licences)
    alias(libs.plugins.google.service)
    alias(libs.plugins.google.crashlytics)
}

// Release signing credentials live in local.properties (gitignored, never
// committed) - falls back to environment variables so CI can sign a
// release from secrets without a keystore ever touching the repo. Absent
// entirely for anyone without release-signing access: the release build
// type then just has no signingConfig assigned (same as before this block
// existed), rather than failing their build.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun releaseSigningProp(key: String): String? = localProperties.getProperty(key) ?: System.getenv(key)

val releaseStoreFile = releaseSigningProp("RELEASE_STORE_FILE")?.let { rootProject.file(it) }

android {
    namespace = "com.pulse.rune.vault"
    compileSdk = 36

    // OnePlus installs to the guest user otherwise; target the owner user.
    installation {
        installOptions += listOf("--user", "0")
    }

    defaultConfig {
        applicationId = "com.pulse.rune.vault"
        minSdk = 24
        targetSdk = 36
        versionCode = 4
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseSigningProp("RELEASE_STORE_PASSWORD")
                keyAlias = releaseSigningProp("RELEASE_KEY_ALIAS")
                keyPassword = releaseSigningProp("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            if (releaseStoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            buildConfigField("Boolean", "LOGGING_ENABLED", "false")
            buildConfigField("Boolean", "AUTOMATION", "false")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"
            )
        }

        debug {
            // Installs next to the release build instead of replacing it.
            applicationIdSuffix = ".debug"
            buildConfigField("Boolean", "LOGGING_ENABLED", "true")
            buildConfigField("Boolean", "AUTOMATION", "false")
        }

        // Build for automated UI runs (Play Store screenshot bot in
        // tools/store-screenshots, UI test bots): a debug build (no FLAG_SECURE, no biometric gate on the Keystore
        // key) plus bot-only bypasses guarded by BuildConfig.AUTOMATION -
        // skip onboarding, seed demo secrets, no analytics, no developer
        // options. Installs as <applicationId>.auto. Never ship it.
        // Library modules have no such type, so they resolve to their debug variant.
        create("automation") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".auto"
            matchingFallbacks += listOf("debug")
            buildConfigField("Boolean", "AUTOMATION", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.startup.runtime)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(platform(libs.koin.bom))
    implementation(libs.koin.core)
    implementation(libs.koin.compose)
    implementation(libs.koin.compose.viewmodel)
    implementation(libs.koin.compose.viewmodel.navigation)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.crashlytics)

    implementation(project(":auth:domain"))
    implementation(project(":auth:data"))
    implementation(project(":core:ui"))
    implementation(project(":common"))
    implementation(project(":store:api"))
    implementation(project(":store:core"))
    implementation(project(":analytics:api"))
    implementation(project(":analytics:core"))
    implementation(project(":backup:api"))
    implementation(project(":backup:core"))

}