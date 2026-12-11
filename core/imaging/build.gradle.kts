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
                    // T-05: cv::imread probe for the instrumented EXIF-consistency test. Debug
                    // only; the release .so has neither the symbol nor the Kotlin wrapper.
                    arguments.add("-DMOGS_BUILD_DIAGNOSTIC_JNI=ON")
                }
            }
        }
        release {
            // ADR 003 deviation, pending human approval: release is limited to the ABIs the
            // trimmed OpenCV build covers. ADR 002's four-ABI release returns as soon as the
            // OpenCV matrix is extended to 32-bit (a 32-bit ABI cannot link a library that was
            // never built for it, so a four-ABI release does not link today).
            ndk {
                abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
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

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
