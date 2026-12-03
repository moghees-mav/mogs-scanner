#include <jni.h>

#include <exception>
#include <string>

#include <opencv2/core.hpp>

#include "mogs/mat_holder.h"

extern "C" JNIEXPORT jint JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeAdd(JNIEnv*, jobject, jint lhs, jint rhs) {
  return lhs + rhs;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeSmokeBuffer(
    JNIEnv*, jobject, jint width, jint height, jint channels) {
  try {
    const mogs::MatHolder holder(width, height, channels);
    return static_cast<jint>(holder.size());
  } catch (const std::exception&) {
    return -1;
  }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeLiveBufferCount(JNIEnv*, jobject) {
  return static_cast<jint>(mogs::MatHolder::liveAllocations());
}

// Reported by the library itself rather than the compile-time CV_VERSION macro, so the test
// fails if the shipped .so is not actually linked against the OpenCV we built.
extern "C" JNIEXPORT jstring JNICALL
Java_com_mogs_scanner_core_imaging_NativeImaging_nativeOpenCvVersion(JNIEnv* env, jobject) {
  try {
    const std::string version = cv::getVersionString();
    return env->NewStringUTF(version.c_str());
  } catch (const std::exception&) {
    return env->NewStringUTF("");
  }
}
