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

std::size_t checkedSize(int width, int height, int channels) {
  if (width <= 0 || height <= 0 || channels <= 0) {
    throw std::invalid_argument("MatHolder dimensions must be positive");
  }
  const auto rows = static_cast<std::size_t>(height);
  const auto columns = static_cast<std::size_t>(width);
  const auto planes = static_cast<std::size_t>(channels);
  if (rows > std::numeric_limits<std::size_t>::max() / columns) {
    throw std::overflow_error("MatHolder width * height overflows");
  }
  const auto pixels = rows * columns;
  if (planes > std::numeric_limits<std::size_t>::max() / pixels) {
    throw std::overflow_error("MatHolder width * height * channels overflows");
  }
  return pixels * planes;
}

void releaseIfOwned(const std::unique_ptr<std::uint8_t[]>& buffer) {
  if (buffer != nullptr) {
    liveCounter().fetch_sub(1, std::memory_order_relaxed);
  }
}

}  // namespace

MatHolder::MatHolder(int width, int height, int channels)
    : size_(checkedSize(width, height, channels)),
      width_(width),
      height_(height),
      channels_(channels) {
  data_ = std::make_unique<std::uint8_t[]>(size_);
  liveCounter().fetch_add(1, std::memory_order_relaxed);
}

MatHolder::~MatHolder() {
  releaseIfOwned(data_);
}

MatHolder::MatHolder(MatHolder&& other) noexcept
    : data_(std::move(other.data_)),
      size_(other.size_),
      width_(other.width_),
      height_(other.height_),
      channels_(other.channels_) {
  other.size_ = 0;
  other.width_ = 0;
  other.height_ = 0;
  other.channels_ = 0;
}

MatHolder& MatHolder::operator=(MatHolder&& other) noexcept {
  if (this == &other) {
    return *this;
  }
  releaseIfOwned(data_);
  data_ = std::move(other.data_);
  size_ = other.size_;
  width_ = other.width_;
  height_ = other.height_;
  channels_ = other.channels_;
  other.size_ = 0;
  other.width_ = 0;
  other.height_ = 0;
  other.channels_ = 0;
  return *this;
}

int MatHolder::liveAllocations() noexcept {
  return liveCounter().load(std::memory_order_relaxed);
}

}  // namespace mogs
