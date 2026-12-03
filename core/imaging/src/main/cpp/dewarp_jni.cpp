#include <jni.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <memory>
#include <string>
#include <vector>

#include <opencv2/core.hpp>
#include <opencv2/imgcodecs.hpp>

#include "mogs/dewarp.h"
#include "mogs/jni_util.h"

namespace {

using mogs::dewarp::Aspect;
using mogs::dewarp::Contour;
using mogs::dewarp::DewarpError;
using mogs::dewarp::DewarpStats;
using mogs::dewarp::Edge;
using mogs::dewarp::ImageSize;
using mogs::dewarp::Map;
using mogs::dewarp::OutputSize;
using mogs::dewarp::Point2d;

void throwIllegalState(JNIEnv* env, const std::string& message) {
  mogs::jni::throwJava(env, "java/lang/IllegalStateException", message);
}

std::vector<Point2d> readPoints(JNIEnv* env, jfloatArray array, const char* name) {
  std::vector<Point2d> points;
  if (array == nullptr) {
    return points;
  }
  const jsize length = env->GetArrayLength(array);
  if (length % 2 != 0) {
    throw DewarpError(std::string(name) + ": expected an even number of floats");
  }
  std::vector<jfloat> buffer(static_cast<std::size_t>(length));
  env->GetFloatArrayRegion(array, 0, length, buffer.data());
  points.resize(static_cast<std::size_t>(length / 2));
  for (jsize i = 0; i < length / 2; ++i) {
    points[static_cast<std::size_t>(i)] =
        Point2d{static_cast<double>(buffer[static_cast<std::size_t>(2 * i)]),
                static_cast<double>(buffer[static_cast<std::size_t>(2 * i + 1)])};
  }
  return points;
}

Map* handleToMap(jlong handle) { return reinterpret_cast<Map*>(handle); }

std::string fromJavaString(JNIEnv* env, jstring value, const char* name) {
  if (value == nullptr) {
    throw DewarpError(std::string(name) + " is null");
  }
  const char* chars = env->GetStringUTFChars(value, nullptr);
  if (chars == nullptr) {
    throw DewarpError(std::string(name) + " is not a valid UTF-8 string");
  }
  std::string result(chars);
  env->ReleaseStringUTFChars(value, chars);
  return result;
}

Aspect parseAspect(jint value) {
  switch (value) {
    case 0:
      return Aspect::kAuto;
    case 1:
      return Aspect::kA4;
    case 2:
      return Aspect::kLetter;
    case 3:
      return Aspect::kA5;
    case 4:
      return Aspect::kOriginal;
    default:
      throw DewarpError("unknown aspect value");
  }
}

Edge parseEdge(jint value) {
  switch (value) {
    case 0:
      return Edge::kTop;
    case 1:
      return Edge::kBottom;
    case 2:
      return Edge::kLeft;
    case 3:
      return Edge::kRight;
    default:
      throw DewarpError("unknown edge value");
  }
}

// B1 measurement: max and p99.9 of ||bilinear coarse-mesh map - exact Map::eval||, in source px,
// over every output pixel. The histogram is 1e-4 px wide per bin; bins above 100 px saturate.
std::array<double, 2> meshInterpolationError(const Map& map) {
  std::vector<cv::Vec2d> mesh;
  mogs::dewarp::buildCoarseMesh(map, mesh);
  const OutputSize output = map.output();

  constexpr double kBinWidth = 1e-4;
  constexpr std::size_t kMaxBin = 1000000;  // 100 px
  std::vector<std::uint32_t> histogram(kMaxBin + 1, 0);
  std::size_t count = 0;
  double max_difference = 0.0;
  cv::Mat strip_map;
  constexpr int kStripRows = 256;

  for (int y0 = 0; y0 < output.height; y0 += kStripRows) {
    const int strip_height = std::min(kStripRows, output.height - y0);
    strip_map.create(strip_height, output.width, CV_32FC2);
    mogs::dewarp::buildStripMap(map, mesh, y0, strip_map);
    for (int row = 0; row < strip_height; ++row) {
      const int y = y0 + row;
      const double v = static_cast<double>(y) / static_cast<double>(output.height - 1);
      const cv::Vec2f* mapped = strip_map.ptr<cv::Vec2f>(row);
      for (int x = 0; x < output.width; ++x) {
        const double u = static_cast<double>(x) / static_cast<double>(output.width - 1);
        const Point2d exact = map.eval(u, v);
        const double dx = static_cast<double>(mapped[x][0]) - exact.x;
        const double dy = static_cast<double>(mapped[x][1]) - exact.y;
        const double difference = std::hypot(dx, dy);
        if (difference > max_difference) {
          max_difference = difference;
        }
        std::size_t bin = static_cast<std::size_t>(difference / kBinWidth);
        if (bin > kMaxBin) {
          bin = kMaxBin;
        }
        ++histogram[bin];
        ++count;
      }
    }
  }

  if (count == 0) {
    throw DewarpError("mesh interpolation measurement has no pixels");
  }
  const std::size_t threshold = (count * 999U + 999U) / 1000U;  // ceil(count * 0.999)
  std::size_t cumulative = 0;
  double p999 = 0.0;
  for (std::size_t bin = 0; bin <= kMaxBin; ++bin) {
    cumulative += histogram[bin];
    if (cumulative >= threshold) {
      p999 = static_cast<double>(bin) * kBinWidth;
      break;
    }
  }
  return {max_difference, p999};
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeCreate(
    JNIEnv* env, jobject, jint image_width, jint image_height, jfloatArray top, jfloatArray bottom,
    jfloatArray left, jfloatArray right, jint aspect, jint target_dpi) {
  try {
    Contour contour;
    contour.top = readPoints(env, top, "top");
    contour.bottom = readPoints(env, bottom, "bottom");
    contour.left = readPoints(env, left, "left");
    contour.right = readPoints(env, right, "right");
    auto map = std::make_unique<Map>(contour, ImageSize{image_width, image_height},
                                     parseAspect(aspect), target_dpi);
    return reinterpret_cast<jlong>(map.release());
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return 0;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeFreeDewarp(JNIEnv* env, jobject,
                                                                jlong handle) {
  try {
    delete handleToMap(handle);
  } catch (...) {
    mogs::jni::translateCurrentException(env);
  }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeOutputSize(JNIEnv* env, jobject,
                                                                 jlong handle) {
  Map* map = handleToMap(handle);
  if (map == nullptr) {
    throwIllegalState(env, "dewarp session is closed");
    return nullptr;
  }
  try {
    const OutputSize output = map->output();
    jint values[2] = {static_cast<jint>(output.width), static_cast<jint>(output.height)};
    jintArray result = env->NewIntArray(2);
    if (result != nullptr) {
      env->SetIntArrayRegion(result, 0, 2, values);
    }
    return result;
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return nullptr;
  }
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeMinCellAreaRatio(JNIEnv* env, jobject,
                                                                       jlong handle) {
  Map* map = handleToMap(handle);
  if (map == nullptr) {
    throwIllegalState(env, "dewarp session is closed");
    return 0.0;
  }
  try {
    return static_cast<jdouble>(map->minCellAreaRatio());
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return 0.0;
  }
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeMeshInterpolationError(JNIEnv* env, jobject,
                                                                            jlong handle) {
  Map* map = handleToMap(handle);
  if (map == nullptr) {
    throwIllegalState(env, "dewarp session is closed");
    return nullptr;
  }
  try {
    const std::array<double, 2> stats = meshInterpolationError(*map);
    jdouble values[2] = {static_cast<jdouble>(stats[0]), static_cast<jdouble>(stats[1])};
    jdoubleArray result = env->NewDoubleArray(2);
    if (result != nullptr) {
      env->SetDoubleArrayRegion(result, 0, 2, values);
    }
    return result;
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return nullptr;
  }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeSampleBoundary(JNIEnv* env, jobject,
                                                                    jlong handle, jint edge,
                                                                    jint count) {
  Map* map = handleToMap(handle);
  if (map == nullptr) {
    throwIllegalState(env, "dewarp session is closed");
    return nullptr;
  }
  try {
    if (count < 2) {
      throw DewarpError("sample count must be >= 2");
    }
    const Edge parsed = parseEdge(edge);
    std::vector<jfloat> values(static_cast<std::size_t>(count) * 2);
    for (jint i = 0; i < count; ++i) {
      const double u = static_cast<double>(i) / static_cast<double>(count - 1);
      const Point2d point = map->boundarySample(parsed, u);
      values[static_cast<std::size_t>(2 * i)] = static_cast<jfloat>(point.x);
      values[static_cast<std::size_t>(2 * i + 1)] = static_cast<jfloat>(point.y);
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(values.size()));
    if (result != nullptr) {
      env->SetFloatArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    }
    return result;
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return nullptr;
  }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeSampleMap(JNIEnv* env, jobject, jlong handle,
                                                                jint columns, jint rows) {
  Map* map = handleToMap(handle);
  if (map == nullptr) {
    throwIllegalState(env, "dewarp session is closed");
    return nullptr;
  }
  try {
    if (columns < 2 || rows < 2) {
      throw DewarpError("map sample needs at least 2 columns and 2 rows");
    }
    std::vector<jfloat> values(static_cast<std::size_t>(columns) * rows * 2);
    for (jint row = 0; row < rows; ++row) {
      const double v = static_cast<double>(row) / static_cast<double>(rows - 1);
      for (jint column = 0; column < columns; ++column) {
        const double u = static_cast<double>(column) / static_cast<double>(columns - 1);
        const Point2d point = map->eval(u, v);
        const std::size_t offset =
            (static_cast<std::size_t>(row) * static_cast<std::size_t>(columns) +
             static_cast<std::size_t>(column)) *
            2;
        values[offset] = static_cast<jfloat>(point.x);
        values[offset + 1] = static_cast<jfloat>(point.y);
      }
    }
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(values.size()));
    if (result != nullptr) {
      env->SetFloatArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    }
    return result;
  } catch (...) {
    mogs::jni::translateCurrentException(env);
    return nullptr;
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_mogs_scanner_core_imaging_NativeDewarp_nativeDewarpFile(
    JNIEnv* env, jobject, jlong handle, jstring source_path, jstring destination_path,
    jint interpolation, jint strip_rows) {
  Map* map = handleToMap(handle);
  if (map == nullptr) {
    throwIllegalState(env, "dewarp session is closed");
    return;
  }
  try {
    const std::string source = fromJavaString(env, source_path, "sourcePath");
    const std::string destination = fromJavaString(env, destination_path, "destinationPath");
    const cv::Mat image = cv::imread(source, cv::IMREAD_COLOR);
    if (image.empty()) {
      throw DewarpError("cannot read source image: " + source);
    }
    cv::Mat output;
    DewarpStats stats;
    mogs::dewarp::dewarpStrips(image, output, *map, strip_rows, interpolation, &stats);
    if (!cv::imwrite(destination, output)) {
      throw DewarpError("cannot write destination image: " + destination);
    }
  } catch (...) {
    mogs::jni::translateCurrentException(env);
  }
}
