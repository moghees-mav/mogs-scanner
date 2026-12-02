#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>

namespace mogs {

// Stand-in for the RAII Mat holder until OpenCV lands in T-02b.
// Owns exactly one heap buffer and releases it in the destructor.
class MatHolder {
 public:
  MatHolder(int width, int height, int channels);
  ~MatHolder();

  MatHolder(const MatHolder&) = delete;
  MatHolder& operator=(const MatHolder&) = delete;
  MatHolder(MatHolder&& other) noexcept;
  MatHolder& operator=(MatHolder&& other) noexcept;

  std::uint8_t* data() noexcept { return data_.get(); }
  const std::uint8_t* data() const noexcept { return data_.get(); }
  std::size_t size() const noexcept { return size_; }
  int width() const noexcept { return width_; }
  int height() const noexcept { return height_; }
  int channels() const noexcept { return channels_; }
  bool empty() const noexcept { return data_ == nullptr; }

  // Number of holders that currently own a buffer. Used by the leak test.
  static int liveAllocations() noexcept;

 private:
  std::unique_ptr<std::uint8_t[]> data_;
  std::size_t size_ = 0;
  int width_ = 0;
  int height_ = 0;
  int channels_ = 0;
};

}  // namespace mogs
