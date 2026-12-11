#include <jni.h>

#include <exception>
#include <stdexcept>
#include <string>
#include <vector>

#include <opencv2/core.hpp>
#include <opencv2/imgcodecs.hpp>

#include "mogs/jni_util.h"
#include "mogs/mat_holder.h"
#include "mogs/normalize.h"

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

namespace {

std::string fromJavaString(JNIEnv* env, jstring value, const char* name) {
  if (value == nullptr) {
    throw std::invalid_argument(std::string(name) + " must not be null");
  }
  const char* utf = env->GetStringUTFChars(value, nullptr);
  if (utf == nullptr) {
    throw std::runtime_error(std::string("cannot read ") + name);
  }
  const std::string result(utf);
  env->ReleaseStringUTFChars(value, utf);
  return result;
}

}  // namespace

// T-07a import: upright, EXIF-free, <= max_pixels JPEG. Pixels never cross JNI.
extern "C" JNIEXPORT void JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeNormalizeFile(
    JNIEnv* env, jobject, jstring source_path, jstring destination_path, jlong max_pixels,
    jint reduced) {
  try {
    const std::string source = fromJavaString(env, source_path, "sourcePath");
    const std::string destination = fromJavaString(env, destination_path, "destinationPath");
    mogs::normalize::normalizeFile(source, destination, static_cast<long long>(max_pixels),
                                   static_cast<int>(reduced));
  } catch (...) {
    mogs::jni::translateCurrentException(env);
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

// T-07a test helpers. They exist so the JNI exception guard and the 108 MP no-OOM check can be
// exercised on device without shipping either path or a giant fixture in the repo.
extern "C" JNIEXPORT jstring JNICALL
Java_com_mogs_scanner_core_imaging_diag_JniProbe_nativeExceptionGuardProbe(JNIEnv* env, jobject) {
  try {
    jclass original = env->FindClass("java/lang/IllegalStateException");
    if (original == nullptr) {
      return nullptr;
    }
    env->ThrowNew(original, "original exception");
    // The helper must not clobber the pending exception with this second one.
    mogs::jni::throwJava(env, "java/lang/IllegalArgumentException", "replacement exception");

    jthrowable pending = env->ExceptionOccurred();
    if (pending == nullptr) {
      return env->NewStringUTF("<none>");
    }
    env->ExceptionClear();
    jclass throwable_class = env->FindClass("java/lang/Throwable");
    jclass class_class = env->FindClass("java/lang/Class");
    if (throwable_class == nullptr || class_class == nullptr) {
      return env->NewStringUTF("<unreadable>");
    }
    jmethodID get_class = env->GetMethodID(throwable_class, "getClass", "()Ljava/lang/Class;");
    jmethodID get_name = env->GetMethodID(class_class, "getName", "()Ljava/lang/String;");
    jobject pending_class = env->CallObjectMethod(pending, get_class);
    jstring name = static_cast<jstring>(env->CallObjectMethod(pending_class, get_name));
    if (env->ExceptionCheck() || name == nullptr) {
      env->ExceptionClear();
      return env->NewStringUTF("<unreadable>");
    }
    const char* chars = env->GetStringUTFChars(name, nullptr);
    const std::string result = chars == nullptr ? "<unreadable>" : std::string(chars);
    if (chars != nullptr) {
      env->ReleaseStringUTFChars(name, chars);
    }
    return env->NewStringUTF(result.c_str());
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return nullptr;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_mogs_scanner_core_imaging_diag_JniProbe_nativeWriteSyntheticJpeg(
    JNIEnv* env, jobject, jstring path, jint width, jint height) {
  try {
    if (width < 1 || height < 1 ||
        static_cast<long long>(width) * height > 120000000LL) {
      throw std::invalid_argument("synthetic image size is outside the test bound");
    }
    const std::string destination = fromJavaString(env, path, "path");
    // Single channel and one constant value: 108 MP of pixels, a very small JPEG, and no need for
    // a Java Bitmap anywhere in the test.
    const cv::Mat image(height, width, CV_8UC1, cv::Scalar(255));
    const std::vector<int> parameters{cv::IMWRITE_JPEG_QUALITY, 40};
    if (!cv::imwrite(destination, image, parameters)) {
      throw std::runtime_error("cannot write synthetic JPEG: " + destination);
    }
  } catch (...) {
    mogs::jni::translateCurrentException(env);
  }
}

#endif  // MOGS_DIAGNOSTIC_JNI
