plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val run = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
// Δημόσιο αποθετήριο: το κλειδί υπογραφής ΔΕΝ βρίσκεται εδώ. Έρχεται από τα Actions secrets.
val ks = System.getenv("KEYSTORE_FILE")
android {
    namespace = "gr.georgesklap.kgps"
    compileSdk = 35
    defaultConfig {
        applicationId = "gr.georgesklap.kgps"
        minSdk = 29; targetSdk = 35
        versionCode = run; versionName = "1.$run"
        buildConfigField("String", "REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: "georgesklap/IVECOgps"}\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    if (ks != null) signingConfigs { create("release") { storeFile = file(ks); storePassword = System.getenv("KEYSTORE_PASSWORD"); keyAlias = "kgps"; keyPassword = System.getenv("KEYSTORE_PASSWORD") } }
    buildTypes { release { isMinifyEnabled = false; if (ks != null) signingConfig = signingConfigs.getByName("release") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.maplibre.gl:android-sdk:11.8.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
tasks.withType<Test> { maxHeapSize = "3g"; testLogging { showStandardStreams = true; events("passed", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }
