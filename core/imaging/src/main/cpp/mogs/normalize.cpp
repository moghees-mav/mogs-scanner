#include "mogs/normalize.h"

#include <algorithm>
#include <cmath>
#include <string>
#include <vector>

#include <opencv2/core.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>

namespace mogs::normalize {
namespace {

int reducedFlag(int reduced) {
  switch (reduced) {
    case 1:
      return cv::IMREAD_COLOR;
    case 2:
      return cv::IMREAD_REDUCED_COLOR_2;
    case 4:
      return cv::IMREAD_REDUCED_COLOR_4;
    case 8:
      return cv::IMREAD_REDUCED_COLOR_8;
    default:
      throw std::invalid_argument("reduced must be one of 1, 2, 4, 8");
  }
}

}  // namespace

void normalizeFile(const std::string& source_path, const std::string& destination_path,
                   long long max_pixels, int reduced) {
  if (source_path.empty() || destination_path.empty()) {
    throw std::invalid_argument("source and destination paths must not be empty");
  }
  if (max_pixels <= 0) {
    throw std::invalid_argument("max_pixels must be positive");
  }

  const int flags = reducedFlag(reduced);
  cv::Mat image = cv::imread(source_path, flags);
  if (image.empty()) {
    throw std::runtime_error("cannot read source image: " + source_path);
  }

  const long long pixels = static_cast<long long>(image.cols) * image.rows;
  if (pixels > max_pixels) {
    const double scale = std::sqrt(static_cast<double>(max_pixels) / static_cast<double>(pixels));
    const int width = std::max(1, static_cast<int>(std::floor(image.cols * scale)));
    const int height = std::max(1, static_cast<int>(std::floor(image.rows * scale)));
    cv::Mat resized;
    cv::resize(image, resized, cv::Size(width, height), 0.0, 0.0, cv::INTER_AREA);
    image = resized;
  }

  const std::vector<int> parameters{cv::IMWRITE_JPEG_QUALITY, 95};
  if (!cv::imwrite(destination_path, image, parameters)) {
    throw std::runtime_error("cannot write destination image: " + destination_path);
  }
}

}  // namespace mogs::normalize
