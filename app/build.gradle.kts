plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "deciqueue.app"
    compileSdk = 35

    defaultConfig {
        // Fixed for ever once uploaded to Google Play (plan, Q14).
        applicationId = "io.github.miqueiasdernier.deciqueue"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The relay the app creates its mailboxes on. Kept out of the public
        // repository: -Pdeciqueue.relay=https://… or DECIQUEUE_RELAY. The person
        // can change it on the New connection screen.
        val relay = (project.findProperty("deciqueue.relay") as String?) ?: System.getenv("DECIQUEUE_RELAY") ?: ""
        buildConfigField("String", "RELAY_URL", "\"" + relay + "\"")
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            // Upload key only from the environment; never committed (README).
            val ks = System.getenv("DQ_UPLOAD_KEYSTORE")
            if (ks != null) {
                signingConfig = signingConfigs.create("upload") {
                    storeFile = file(ks)
                    storePassword = System.getenv("DQ_UPLOAD_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("DQ_UPLOAD_KEY_ALIAS")
                    keyPassword = System.getenv("DQ_UPLOAD_KEY_PASSWORD")
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(project(":v1"))
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.core:core-ktx:1.13.1")
    // UnifiedPush connector (Apache-2.0), no Google services: 3.0.x is built
    // with Kotlin 2.0, like this project.
    implementation("org.unifiedpush.android:connector:3.0.10")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // UI tests on a device (scripts/ui-matrix.sh runs them across screen sizes,
    // navigation modes and font scales). All Apache-2.0.
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
