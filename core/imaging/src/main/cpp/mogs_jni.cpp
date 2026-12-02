#include <jni.h>

#include <exception>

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
