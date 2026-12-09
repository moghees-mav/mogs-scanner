plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mogs.scanner.core.model"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // `api`: Flow and suspend are part of PageRepository's public contract, so consumers of the
    // interface get coroutines without declaring it themselves. Pinned to the version the app graph
    // already resolves (ADR 008 2.2).
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
}
