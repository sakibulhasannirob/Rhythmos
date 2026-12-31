plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.taikoris.rhythmos"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.taikoris.rhythmos"
        minSdk = 26
        targetSdk = 36
        versionCode = 50
        versionName = "2.8.6"
    }

    val keystorePath = System.getenv("RHYTHMOS_KEYSTORE")
    // CI must never publish a debug-signed APK: a missing signing secret
    // would silently produce an update no installed copy can accept.
    if (System.getenv("CI") == "true" && keystorePath.isNullOrBlank()) {
        throw GradleException("RHYTHMOS_KEYSTORE secret missing; refusing debug-signed CI build")
    }
    if (!keystorePath.isNullOrBlank()) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("RHYTHMOS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RHYTHMOS_KEY_ALIAS") ?: "rhythmos"
                keyPassword = System.getenv("RHYTHMOS_KEYSTORE_PASSWORD")
            }
        }
        buildTypes {
            getByName("debug") { signingConfig = signingConfigs.getByName("release") }
            getByName("release") { signingConfig = signingConfigs.getByName("release") }
        }
    }

    sourceSets.getByName("main").assets.srcDir(rootProject.file("licenses"))
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime:2.11.1")
    implementation(platform("androidx.compose:compose-bom:2025.11.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media3:media3-exoplayer:1.9.4")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.4")
    implementation("androidx.media3:media3-session:1.9.4")
    implementation("androidx.media3:media3-ui:1.9.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // YouTube signature/n deciphering + BotGuard PoToken (GPL-3.0, pinned).
    implementation("com.github.ZemerTeam:zemer-cipher:792714e")
    // zemer-cipher logs through Timber (compileOnly there, needed at runtime).
    implementation("com.jakewharton.timber:timber:5.0.1")
    testImplementation("junit:junit:4.13.2")
}

// v2.5.9 resolve-timeout fix
