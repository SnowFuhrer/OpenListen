import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.openlisten"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.openlisten"
        minSdk = 29
        targetSdk = 36
        versionCode = 4
        versionName = "0.4"
    }

    // Only set when GitHub Actions builds a release. See scripts/setup-signing.sh.
    val keystore = providers.environmentVariable("SIGNING_KEYSTORE_FILE").orNull
    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = providers.environmentVariable("SIGNING_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("SIGNING_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("SIGNING_KEY_PASSWORD").get()
        }
        buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("release") }
    }

    buildFeatures { compose = true }
    // The speech recogniser is 24 MB, or 9 MB compressed, and releases are downloaded whole.
    packaging { jniLibs.useLegacyPackaging = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Captions need a 64-bit ARM phone. Leaving out the recogniser elsewhere, instead of using
// abiFilters, still lets every other phone install the app.
androidComponents.onVariants { variant ->
    val without = mutableListOf("armeabi-v7a", "x86")
    if (variant.buildType != "debug") without += "x86_64" // for the emulator
    without.forEach {
        variant.packaging.jniLibs.excludes.add("lib/$it/libsherpa-onnx-jni.so")
        variant.packaging.jniLibs.excludes.add("lib/$it/libonnxruntime.so")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.coroutines.android)
    implementation(libs.sherpa.onnx) { artifact { type = "aar" } }
}
