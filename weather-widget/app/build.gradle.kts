plugins {
    id("com.android.application")
    // Glance and the settings screen use @Composable, so the Compose compiler is needed
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.weatherwidget"
    // The current AndroidX libraries need Android 37.1 (a minor API level) to compile against
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.weatherwidget"
        minSdk = 37          // Android 17
        targetSdk = 37
        versionCode = 2
        versionName = "1.1"

        // API keys are entered in the app, so the APK normally has none and is safe to share.
        // For a private build with your own keys built in, set the Gradle property
        // embedKeys=true, plus OWM_API_KEY and CARTO_API_KEY (build_apk.sh --embed-keys does this).
        val embedKeys = project.findProperty("embedKeys") == "true"
        listOf("OWM_API_KEY", "CARTO_API_KEY").forEach { name ->
            val key = if (embedKeys) project.findProperty(name) ?: "" else ""
            buildConfigField("String", name, "\"$key\"")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // For installing on your own phone: signed with the debug key, so it installs over
            // debug builds. Publishing the app would need its own signing key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    // Widget
    implementation("androidx.glance:glance-appwidget:1.2.0")

    // Hourly background updates
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    // Radar screen and settings screen
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")

    // Unit tests (./gradlew testDebugUnitTest). Android's own org.json is only a stub
    // in local tests, so the real library is added for them.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
}
