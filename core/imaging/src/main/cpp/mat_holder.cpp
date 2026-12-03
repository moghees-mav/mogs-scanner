#include "mogs/mat_holder.h"

#include <atomic>
#include <limits>
#include <stdexcept>
#include <utility>

namespace mogs {
namespace {

std::atomic<int>& liveCounter() {
  static std::atomic<int> counter{0};
  return counter;
}

int checkedType(int channels) {
  if (channels <= 0 || channels > CV_CN_MAX) {
    throw std::invalid_argument("MatHolder channel count must be between 1 and CV_CN_MAX");
  }
  return CV_MAKETYPE(CV_8U, channels);
}

}  // namespace

MatHolder::MatHolder(int width, int height, int channels) {
  if (width <= 0 || height <= 0) {
    throw std::invalid_argument("MatHolder dimensions must be positive");
  }
  // Reject sizes that cannot be addressed, before OpenCV is asked to allocate.
  const auto columns = static_cast<std::size_t>(width);
  const auto rows = static_cast<std::size_t>(height);
  const auto planes = static_cast<std::size_t>(channels);
  if (rows > std::numeric_limits<std::size_t>::max() / columns ||
      planes > std::numeric_limits<std::size_t>::max() / (rows * columns)) {
    throw std::overflow_error("MatHolder width * height * channels overflows");
  }

  mat_ = cv::Mat(height, width, checkedType(channels));
  if (mat_.empty()) {
    throw std::runtime_error("MatHolder could not allocate its cv::Mat");
  }
  liveCounter().fetch_add(1, std::memory_order_relaxed);
}

MatHolder::~MatHolder() {
  if (!mat_.empty()) {
    liveCounter().fetch_sub(1, std::memory_order_relaxed);
  }
}

MatHolder::MatHolder(MatHolder&& other) noexcept : mat_(std::move(other.mat_)) {
  // Ownership moved between holders, so the number of data-owning holders is unchanged.
}

MatHolder& MatHolder::operator=(MatHolder&& other) noexcept {
  if (this != &other) {
    // The target keeps ownership (of other's data) while other loses it, so the number of
    // data-owning holders drops by exactly one when this holder previously owned data. The
    // leak test asserts on this, and a naive "both had data, so no change" is wrong: the
    // source always ends up empty.
    if (!mat_.empty()) {
      liveCounter().fetch_sub(1, std::memory_order_relaxed);
    }
    // Releases this holder's current buffer, if any.
    mat_ = std::move(other.mat_);
  }
  return *this;
}

int MatHolder::liveAllocations() noexcept {
  return liveCounter().load(std::memory_order_relaxed);
}

}  // namespace mogs
