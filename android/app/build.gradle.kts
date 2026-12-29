import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val configuredServer = providers.gradleProperty("talkieServerUrl")
    .orElse("https://talkie.example.invalid:9443/talkie/").get()
val configuredUri = URI(configuredServer)
require(configuredUri.scheme == "https" && configuredUri.host != null && configuredUri.userInfo == null &&
    configuredUri.rawQuery == null && configuredUri.rawFragment == null) { "talkieServerUrl must be a credential-free HTTPS base URL" }
android {
    namespace = "com.smarttalkie"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.smarttalkie"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "DEFAULT_SERVER", "\"${configuredServer.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug"; versionNameSuffix = "-debug" }
        release { isMinifyEnabled = false }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // This revision includes upstream fixes for microphone shutdown and audio processing.
    implementation("io.github.webrtc-sdk:android:137.7151.05")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
