#pragma once

#include <cstddef>
#include <cstdint>

#include <opencv2/core.hpp>

namespace mogs {

// RAII owner of exactly one cv::Mat.
//
// The destructor releases the Mat's reference, so the pixel buffer is freed when the last
// holder goes away. Copy construction and copy assignment are deleted to keep ownership
// unique; both are movable, and a move transfers ownership without a copy.
class MatHolder {
 public:
  // Allocates height x width x channels of 8-bit data (CV_8UC<channels>).
  // Throws std::invalid_argument on non-positive dimensions or an unsupported channel count.
  MatHolder(int width, int height, int channels);
  ~MatHolder();

  MatHolder(const MatHolder&) = delete;
  MatHolder& operator=(const MatHolder&) = delete;
  MatHolder(MatHolder&& other) noexcept;
  MatHolder& operator=(MatHolder&& other) noexcept;

  // The owned matrix. Never null; `empty()` reports whether it currently holds data.
  cv::Mat& mat() noexcept { return mat_; }
  const cv::Mat& mat() const noexcept { return mat_; }

  std::uint8_t* data() noexcept {
    return mat_.empty() ? nullptr : mat_.ptr<std::uint8_t>();
  }
  const std::uint8_t* data() const noexcept {
    return mat_.empty() ? nullptr : mat_.ptr<std::uint8_t>();
  }

  // Total pixel bytes (rows * cols * elemSize), not the number of elements.
  std::size_t size() const noexcept {
    return mat_.empty() ? 0 : mat_.total() * mat_.elemSize();
  }

  int width() const noexcept { return mat_.empty() ? 0 : mat_.cols; }
  int height() const noexcept { return mat_.empty() ? 0 : mat_.rows; }
  int channels() const noexcept { return mat_.empty() ? 0 : mat_.channels(); }
  bool empty() const noexcept { return mat_.empty(); }

  // Number of holders that currently own a non-empty matrix. Used by the leak test.
  static int liveAllocations() noexcept;

 private:
  cv::Mat mat_;
};

}  // namespace mogs
