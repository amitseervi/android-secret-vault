plugins {
    `kotlin-dsl`
}

gradlePlugin {
    plugins {
        create("pulseRuneCommonAndroidPlugin") {
            id = "pulse.rune.common.android"
            implementationClass = "com.pulse.rune.plugins.PulseRuneCommonAndroidPlugin"
        }
        create("OpenSourceLicencePlugin") {
            id = "pulse.rune.licences"
            implementationClass = "com.pulse.rune.plugins.OpenSourceLicencePlugin"
        }
    }
}

repositories {
    google()
    mavenCentral()
}

dependencies {
    // Only for the androidComponents API the licence plugin hooks into -
    // the consuming project already supplies AGP at runtime.
    compileOnly(libs.android.gradle.plugin)
}
