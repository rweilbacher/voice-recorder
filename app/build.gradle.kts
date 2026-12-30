plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.roland.recorder"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.roland.recorder"
        minSdk = 29
        targetSdk = 36
        versionName = providers.gradleProperty("appVersion").get()
        // 0.8.1 becomes 8001, so a higher version always has a higher code.
        versionCode = versionName!!.split('.').map(String::toInt).let { it[0] * 1_000_000 + it[1] * 1000 + it.getOrElse(2) { 0 } }
        ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        // The key isn't in the repository. Without it, builds are signed with the computer's own debug key.
        val key = file("prototype.jks")
        if (key.exists()) create("prototype") {
            storeFile = key
            storePassword = "prototype"
            keyAlias = "prototype"
            keyPassword = "prototype"
        }
    }
    buildTypes {
        val signing = signingConfigs.findByName("prototype") ?: signingConfigs.getByName("debug")
        debug { signingConfig = signing }
        release {
            signingConfig = signing
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    packaging {
        jniLibs.excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        // Compresses the libraries and the code, which more than halves the download.
        jniLibs.useLegacyPackaging = true
        dex.useLegacyPackaging = true
    }
    buildFeatures { compose = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric downloads Android while the tests run. Maven Central often refuses that on GitHub, so this uses Google's copy of it.
        unitTests.all { it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2") }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.3")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("k2-fsa:sherpa-onnx:2.0.4@aar") // Finds the pauses, removes noise and runs Parakeet. Cohere runs through native/.
    implementation("org.apache.commons:commons-compress:1.28.0") // Unpacks Parakeet's download.
    testImplementation("junit:junit:4.13.2")
    testImplementation(platform("androidx.compose:compose-bom:2025.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.16")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
