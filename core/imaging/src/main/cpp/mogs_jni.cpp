#include <jni.h>

#include <exception>
#include <stdexcept>
#include <string>
#include <vector>

#include <opencv2/core.hpp>
#include <opencv2/imgcodecs.hpp>

#include "mogs/jni_util.h"
#include "mogs/mat_holder.h"

extern "C" JNIEXPORT jint JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeAdd(JNIEnv* env, jobject, jint lhs,
                                                          jint rhs) {
  try {
    return lhs + rhs;
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return 0;
  }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeSmokeBuffer(
    JNIEnv* env, jobject, jint width, jint height, jint channels) {
  try {
    const mogs::MatHolder holder(width, height, channels);
    return static_cast<jint>(holder.size());
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return 0;
  }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeLiveBufferCount(JNIEnv* env, jobject) {
  try {
    return static_cast<jint>(mogs::MatHolder::liveAllocations());
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return 0;
  }
}

// Reported by the library itself rather than the compile-time CV_VERSION macro, so the test
// fails if the shipped .so is not actually linked against the OpenCV we built.
extern "C" JNIEXPORT jstring JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeOpenCvVersion(JNIEnv* env, jobject) {
  try {
    const std::string version = cv::getVersionString();
    return env->NewStringUTF(version.c_str());
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return nullptr;
  }
}

// ---------------------------------------------------------------------------------------------
// T-05 diagnostic probe (ADR 007 section 4.7). Compiled only when the debug variant passes
// -DMOGS_BUILD_DIAGNOSTIC_JNI=ON, and the Kotlin side lives in src/debug, so release builds carry
// neither half (AGENT_RULES 3: test-only code never ships in src/main).
//
// It exists so an instrumented test can compare what `cv::imread` does with EXIF orientation
// against what ExifOrientation + CoordinateMapper assume. If they ever disagree, capture is wrong
// for every page and the slice must stop; see the test.
// ---------------------------------------------------------------------------------------------
#ifdef MOGS_DIAGNOSTIC_JNI

extern "C" JNIEXPORT jintArray JNICALL
Java_com_mogs_scanner_core_imaging_diag_ImreadProbe_nativeProbe(JNIEnv* env, jobject,
                                                               jstring path) {
  try {
    if (path == nullptr) {
      throw std::invalid_argument("path must not be null");
    }
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (utf == nullptr) {
      throw std::runtime_error("cannot read the path string");
    }
    const std::string file(utf);
    env->ReleaseStringUTFChars(path, utf);

    // IMREAD_COLOR decodes to BGR. OpenCV applies the EXIF orientation tag unless
    // IMREAD_IGNORE_ORIENTATION is passed, which is the behaviour the pipeline relies on.
    const cv::Mat image = cv::imread(file, cv::IMREAD_COLOR);
    if (image.empty()) {
      throw std::runtime_error("cv::imread returned an empty Mat for " + file);
    }

    constexpr int kCells = 3;
    std::vector<int> out;
    out.reserve(static_cast<size_t>(3 + kCells * kCells * 3));
    out.push_back(image.cols);
    out.push_back(image.rows);
    out.push_back(image.channels());
    for (int cy = 0; cy < kCells; ++cy) {
      for (int cx = 0; cx < kCells; ++cx) {
        const int x0 = cx * image.cols / kCells;
        const int x1 = (cx + 1) * image.cols / kCells;
        const int y0 = cy * image.rows / kCells;
        const int y1 = (cy + 1) * image.rows / kCells;
        const cv::Scalar mean = cv::mean(image(cv::Range(y0, y1), cv::Range(x0, x1)));
        out.push_back(cv::saturate_cast<int>(mean[0]));
        out.push_back(cv::saturate_cast<int>(mean[1]));
        out.push_back(cv::saturate_cast<int>(mean[2]));
      }
    }

    jintArray result = env->NewIntArray(static_cast<jsize>(out.size()));
    if (result == nullptr) {
      throw std::runtime_error("cannot allocate the result array");
    }
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return nullptr;
  }
}

#endif  // MOGS_DIAGNOSTIC_JNI
