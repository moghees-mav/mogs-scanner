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
    // no dependencies yet (AGENT_RULES 7: add nothing a slice does not need)
}
