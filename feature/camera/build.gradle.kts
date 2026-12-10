plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.mogs.scanner.feature.camera"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        // `BuildConfig.DEBUG` gates the requested-vs-actual resolution logging (spec 2.4).
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":core:model"))

    // Compose UI for the capture screen.
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)

    // State holder. `api` because the screen's ViewModel type crosses the module boundary into
    // :app, which obtains it from the Activity's ViewModelStoreOwner.
    api(libs.androidx.lifecycle.viewmodel)

    // CameraX (T-05, ADR 007).
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.concurrent.futures)

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // T-06b: Compose layout regression tests. These are the same Compose-BOM-pinned test artifacts
    // :app already uses, not a new library or version (see the slice entry in docs/PROGRESS.md).
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    // The Compose test rule syncs through Espresso; ui-test still declares espresso-core 3.5.0,
    // which crashes on API 36 (removed hidden InputManager.getInstance). Pin the catalog's 3.7.0
    // explicitly so this test APK gets the fix (ADR 007 amendment 7.1).
    androidTestImplementation(libs.androidx.espresso.core)
    // AC4: the EXIF/orientation consistency test calls into :core:imaging's cv::imread probe,
    // which exists only in the debug variant.
    androidTestImplementation(project(":core:imaging"))
}
