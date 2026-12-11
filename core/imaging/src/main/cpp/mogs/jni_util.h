#pragma once

#include <jni.h>

#include <exception>
#include <stdexcept>
#include <string>

// JNI exception translation for :core:imaging (ADR 005 amendment D1).
//
// No C++ exception may cross into the JVM: every entry point wraps its body in
// `try { ... } catch (...) { mogs::jni::translateCurrentException(env); }` and then returns a
// safe default. This header is used by both mogs_jni.cpp and dewarp_jni.cpp.
namespace mogs::jni {

inline void throwJava(JNIEnv* env, const char* class_name, const std::string& message) {
  if (env == nullptr) {
    return;
  }
  // Never clobber a pending Java exception: CheckJNI aborts the process if a second exception is
  // thrown while one is already pending, and the original exception is the useful one.
  if (env->ExceptionCheck()) {
    return;
  }
  jclass clazz = env->FindClass(class_name);
  if (clazz != nullptr) {
    env->ThrowNew(clazz, message.c_str());
  }
}

// Must be called from a catch(...) block: rethrows the in-flight exception and maps it.
// DewarpError derives from std::invalid_argument, so it maps to IllegalArgumentException too.
inline void translateCurrentException(JNIEnv* env) {
  try {
    throw;
  } catch (const std::invalid_argument& error) {
    throwJava(env, "java/lang/IllegalArgumentException", error.what());
  } catch (const std::exception& error) {
    throwJava(env, "java/lang/RuntimeException", error.what());
  } catch (...) {
    throwJava(env, "java/lang/RuntimeException", "unknown native exception");
  }
}

}  // namespace mogs::jni
