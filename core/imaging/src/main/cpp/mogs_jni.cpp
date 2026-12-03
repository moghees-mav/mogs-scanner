#include <jni.h>

#include <exception>
#include <string>

#include <opencv2/core.hpp>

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
