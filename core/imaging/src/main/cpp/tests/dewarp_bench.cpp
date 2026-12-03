// Emulator benchmark for the T-04 dewarp: per-strip and per-page timing plus peak native memory.
//
// Run on the emulator (numbers are emulator numbers, not device numbers):
//   adb shell "cd /data/local/tmp/mogs-dewarp && ./mogs_dewarp_bench full"
// The ASan build runs the same code with a small workload:
//   ./mogs_dewarp_bench_asan small
//
// Memory is reported two ways: the process peak RSS delta (getrusage) and the bionic heap in-use
// delta (mallinfo2), both after the source and destination have been freed.

#include <malloc.h>
#include <sys/resource.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>

#include "mogs/dewarp.h"

namespace {

using mogs::dewarp::Aspect;
using mogs::dewarp::Contour;
using mogs::dewarp::DewarpStats;
using mogs::dewarp::DewarpError;
using mogs::dewarp::ImageSize;
using mogs::dewarp::Map;
using mogs::dewarp::OutputSize;

constexpr double kPi = 3.14159265358979323846;

double peakRssMb() {
  struct rusage usage {};
  if (getrusage(RUSAGE_SELF, &usage) != 0) {
    return -1.0;
  }
  return static_cast<double>(usage.ru_maxrss) / 1024.0;
}

double heapInUseMb() {
  const struct mallinfo2 info = mallinfo2();
  return static_cast<double>(info.uordblks) / (1024.0 * 1024.0);
}

Contour makeContour() {
  Contour contour;
  const int n = 9;
  for (int i = 0; i < n; ++i) {
    const double t = static_cast<double>(i) / static_cast<double>(n - 1);
    contour.top.push_back(
        {0.06 + 0.88 * t, 0.08 + 0.06 * std::sin(kPi * t)});
    contour.bottom.push_back(
        {0.06 + 0.88 * t, 0.90 + 0.05 * std::sin(kPi * t)});
  }
  for (int i = 0; i < n; ++i) {
    const double t = static_cast<double>(i) / static_cast<double>(n - 1);
    const double y = 0.08 + 0.82 * t;
    contour.left.push_back({0.06 + 0.02 * std::sin(kPi * t), y});
    contour.right.push_back({0.94 + 0.015 * std::sin(kPi * t), y});
  }
  return contour;
}

cv::Mat makePage(int width, int height) {
  cv::Mat page(height, width, CV_8UC3);
  for (int y = 0; y < height; ++y) {
    cv::Vec3b* row = page.ptr<cv::Vec3b>(y);
    const double base = 40.0 + 160.0 * (static_cast<double>(y) / std::max(1, height - 1));
    for (int x = 0; x < width; ++x) {
      const double shade = base + 25.0 * std::sin(2.0 * kPi * x / std::max(1, width / 12));
      row[x] = cv::Vec3b(static_cast<uchar>(shade), static_cast<uchar>(shade * 0.98),
                         static_cast<uchar>(shade * 0.94));
    }
  }
  // Horizontal "text" bands, so the benchmark image is not a flat fill.
  for (int y = height / 20; y < height; y += std::max(8, height / 60)) {
    cv::line(page, cv::Point(width / 12, y), cv::Point(width * 11 / 12, y),
             cv::Scalar(20, 20, 20), std::max(1, height / 800));
  }
  return page;
}

struct PageStats {
  int strips = 0;
  double total_ms = 0.0;
  double best_ms = 0.0;
  double strip_mean_ms = 0.0;
  double strip_min_ms = 0.0;
  double strip_max_ms = 0.0;
};

PageStats runPage(const cv::Mat& source, const Map& map, int strip_rows, int repeats) {
  PageStats best;
  best.best_ms = 1e9;
  for (int repeat = 0; repeat < repeats; ++repeat) {
    cv::Mat output;
    DewarpStats stats;
    mogs::dewarp::dewarpStrips(source, output, map, strip_rows, cv::INTER_LINEAR, &stats);
    if (output.empty() || output.type() != CV_8UC3) {
      std::printf("FAIL: empty output\n");
      std::exit(2);
    }
    if (stats.total_ms < best.best_ms) {
      best.best_ms = stats.total_ms;
      best.strips = static_cast<int>(stats.strip_ms.size());
      best.total_ms = stats.total_ms;
      if (!stats.strip_ms.empty()) {
        const auto [low, high] = std::minmax_element(stats.strip_ms.begin(), stats.strip_ms.end());
        double sum = 0.0;
        for (double value : stats.strip_ms) {
          sum += value;
        }
        best.strip_mean_ms = sum / static_cast<double>(stats.strip_ms.size());
        best.strip_min_ms = *low;
        best.strip_max_ms = *high;
      }
    }
  }
  return best;
}

}  // namespace

int main(int argc, char** argv) {
  bool small = false;
  for (int i = 1; i < argc; ++i) {
    if (std::strcmp(argv[i], "small") == 0 || std::strcmp(argv[i], "--small") == 0) {
      small = true;
    }
  }

  std::printf(
      "mogs_dewarp_bench: emulator binary (x86_64 Android), OpenCV %s, coarse mesh %dx%d nodes\n",
      cv::getVersionString().c_str(), mogs::dewarp::kCoarseCols, mogs::dewarp::kCoarseRows);
  const Contour contour = makeContour();
  const double rss_start = peakRssMb();
  const double heap_start = heapInUseMb();

  // ~1 MP preview: same page contour, AUTO size (measured arc lengths).
  {
    const int width = 1000;
    const int height = 1333;
    const cv::Mat source = makePage(width, height);
    const Map map(contour, ImageSize{width, height}, Aspect::kAuto, 0);
    const PageStats stats = runPage(source, map, 256, small ? 1 : 5);
    const OutputSize output = map.output();
    std::printf(
        "preview: source=%dx%d output=%dx%d strips=%d page_ms=%.2f strip_ms_mean=%.2f "
        "strip_min=%.2f strip_max=%.2f\n",
        width, height, output.width, output.height, stats.strips, stats.best_ms,
        stats.strip_mean_ms, stats.strip_min_ms, stats.strip_max_ms);
  }

  double heap_after_preview = heapInUseMb();

  if (!small) {
    // Full export: 12 MP -> A4@200 DPI.
    const int width = 3000;
    const int height = 4000;
    cv::Mat source = makePage(width, height);
    const Map map(contour, ImageSize{width, height}, Aspect::kA4, 200);
    const OutputSize output = map.output();
    const std::size_t source_bytes = source.total() * source.elemSize();
    const std::size_t output_bytes =
        static_cast<std::size_t>(output.width) * output.height * 3U;
    const std::size_t strip_map_bytes = 256U * static_cast<std::size_t>(output.width) * 8U;
    const std::size_t strip_map_last_bytes =
        static_cast<std::size_t>(output.height % 256) *
        static_cast<std::size_t>(output.width) * 8U;
    const std::size_t coarse_map_bytes = static_cast<std::size_t>(mogs::dewarp::kCoarseRows) *
                                         static_cast<std::size_t>(mogs::dewarp::kCoarseCols) *
                                         sizeof(cv::Vec2d);
    const double declared_mib = static_cast<double>(source_bytes + output_bytes + strip_map_bytes +
                                                    strip_map_last_bytes + coarse_map_bytes) /
                                (1024.0 * 1024.0);

    const PageStats stats = runPage(source, map, 256, 3);
    heap_after_preview = heapInUseMb();
    std::printf(
        "full: source=%dx%d output=%dx%d strips=%d page_ms=%.2f strip_ms_mean=%.2f "
        "strip_min=%.2f strip_max=%.2f\n",
        width, height, output.width, output.height, stats.strips, stats.best_ms,
        stats.strip_mean_ms, stats.strip_min_ms, stats.strip_max_ms);
    std::printf(
        "memory_buffers: source_mib=%.2f output_mib=%.2f strip_map_mib=%.2f declared_mib=%.2f\n",
        static_cast<double>(source_bytes) / (1024.0 * 1024.0),
        static_cast<double>(output_bytes) / (1024.0 * 1024.0),
        static_cast<double>(strip_map_bytes) / (1024.0 * 1024.0), declared_mib);
  } else {
    std::printf("full: skipped (small mode)\n");
  }

  const double rss_end = peakRssMb();
  const double heap_end = heapInUseMb();
  std::printf(
      "memory_process: rss_start_mib=%.2f rss_peak_mib=%.2f rss_delta_mib=%.2f "
      "heap_start_mib=%.2f heap_after_preview_mib=%.2f heap_end_mib=%.2f\n",
      rss_start, rss_end, rss_end - rss_start, heap_start, heap_after_preview, heap_end);
  std::printf("mogs_dewarp_bench: PASS\n");
  return 0;
}
