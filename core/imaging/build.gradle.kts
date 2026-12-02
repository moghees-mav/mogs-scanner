plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mogs.scanner.core.imaging"
    compileSdk {
        version = release(37)
    }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        externalNativeBuild {
            cmake {
                arguments.add("-DANDROID_STL=c++_shared")
            }
        }
    }

    buildTypes {
        debug {
            // Dev loop only needs the emulator ABI and modern phones. ADR 002.
            ndk {
                abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
            }
            externalNativeBuild {
                cmake {
                    // Build the ASan/HWASan leak-test executables on every dev build; they are
                    // not packaged into the APK.
                    arguments.add("-DMOGS_BUILD_SANITIZER_TESTS=ON")
                }
            }
        }
        release {
            // Release covers every supported ABI. ADR 002.
            ndk {
                abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"))
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
            if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
                // Keep CMake/Ninja object paths short on Windows. ADR 002.
                buildStagingDirectory = file("C:/b/mogs")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":core:model"))

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
