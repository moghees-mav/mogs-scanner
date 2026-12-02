plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mogs.scanner.feature.editor"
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
    api(project(":core:model"))
    api(project(":core:imaging"))
}
