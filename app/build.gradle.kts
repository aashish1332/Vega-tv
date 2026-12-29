plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "tv.vega.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "tv.vega.tv"
        minSdk = 21
        targetSdk = 34
        versionCode = 35
        versionName = "1.2.23"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // The WireGuard tunnel library uses java.util.Optional / java.time.Instant
        // in its config classes. Without library desugaring those do not exist
        // below API 24/26, so WARP would crash on Android 5-8 TVs (minSdk 21).
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // Backports java.util.Optional / java.time.* (used by WireGuard's
    // com.wireguard.config classes) to API 21-25. Version recommended by the
    // WireGuard tunnel library's README.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.3")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    // Core
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")

    // Compose for TV — only TV widgets are focusable by D-pad by default
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.tv:tv-material:1.0.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Navigation (D-pad back handled in MainActivity)
    implementation("androidx.navigation:navigation-compose:2.8.0")

    // Media3 (ExoPlayer) — native player with D-pad seek
    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-common:$media3")

    // Networking (Vega providers / TMDB / proxy)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jsoup:jsoup:1.18.1")

    // WARP tunnel (official embeddable WireGuard engine) for the
    // player-owned VPN: the player brings WARP up only while it plays.
    implementation("com.wireguard.android:tunnel:1.0.20230427")

    // Images
    implementation("io.coil-kt:coil-compose:2.7.0")

    // SAF document access (downloads + sync)
    implementation("androidx.documentfile:documentfile:1.0.1")

    // Datastore (watchlist / resume / prefs)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // JVM unit tests for pure logic (no Android framework needed)
    testImplementation("junit:junit:4.13.2")
}
