plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.kapt")
}

val trackerCloudUrl = providers.gradleProperty("trackerCloudUrl").orElse("").get().trimEnd('/')
val releaseCloud = providers.gradleProperty("trackerReleaseCloud").orNull == "true"
val yandexCallbackHost = providers.gradleProperty("trackerYandexCallbackHost").orElse("tracker.invalid").get()
require(trackerCloudUrl.isEmpty() || Regex("https://[a-zA-Z0-9.-]+").matches(trackerCloudUrl)) {
    "trackerCloudUrl must be an HTTPS origin without a path or query"
}
require(!releaseCloud || (trackerCloudUrl.isNotEmpty() && yandexCallbackHost != "tracker.invalid" &&
    Regex("[a-zA-Z0-9.-]+").matches(yandexCallbackHost))) {
    "Cloud release requires trackerCloudUrl and trackerYandexCallbackHost"
}

android {
    namespace = "app.medicationtracker"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.medicationtracker"
        minSdk = 26
        targetSdk = 36
        versionCode = 11
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    buildTypes {
        debug {
            applicationIdSuffix = if (trackerCloudUrl.isEmpty()) ".debug" else ".debug.cloud"
            buildConfigField("String", "TRACKER_CLOUD_URL", "\"$trackerCloudUrl\"")
            if (trackerCloudUrl.isNotEmpty()) {
                resValue("string", "app_name_override", "Мои лекарства (облако)")
                manifestPlaceholders["trackerDebugLabel"] = "@string/app_name_override"
            } else {
                manifestPlaceholders["trackerDebugLabel"] = "Мои лекарства"
            }
            manifestPlaceholders["yandexCallbackHost"] = yandexCallbackHost
        }
        release {
            if (releaseCloud) {
                applicationIdSuffix = ".cloud"
                buildConfigField("String", "TRACKER_CLOUD_URL", "\"$trackerCloudUrl\"")
                manifestPlaceholders["yandexCallbackHost"] = yandexCallbackHost
            }
        }
    }
    sourceSets {
        getByName("debug").java.srcDir("src/server/java")
        if (releaseCloud) {
            getByName("release") {
                java.setSrcDirs(listOf("src/server/java"))
                manifest.srcFile("src/cloudRelease/AndroidManifest.xml")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

kapt {
    arguments { arg("room.schemaLocation", "$projectDir/schemas") }
}

dependencies {
    debugImplementation("androidx.credentials:credentials:1.5.0")
    debugImplementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    debugImplementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    if (releaseCloud) {
        releaseImplementation("androidx.credentials:credentials:1.5.0")
        releaseImplementation("androidx.credentials:credentials-play-services-auth:1.5.0")
        releaseImplementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    }
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("com.google.code.gson:gson:2.10.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
