#include <cstdio>
#include <utility>

#include "mogs/mat_holder.h"

namespace {

int fail(const char* message) {
  std::fprintf(stderr, "mogs_mat_leak_test: FAIL: %s\n", message);
  return 1;
}

}  // namespace

int main() {
  const int baseline = mogs::MatHolder::liveAllocations();

  {
    mogs::MatHolder first(16, 16, 1);
    mogs::MatHolder second(8, 8, 4);
    if (first.size() != 256 || second.size() != 256) {
      return fail("unexpected buffer size");
    }

    mogs::MatHolder third(std::move(first));
    second = std::move(third);

    // The move assignment releases second's old buffer, so exactly one holder
    // (second, now owning third's buffer) remains.
    if (mogs::MatHolder::liveAllocations() != baseline + 1) {
      return fail("live allocation count drifted during moves");
    }
    if (!first.empty() || !third.empty() || second.empty()) {
      return fail("move did not transfer ownership");
    }
    if (second.size() != 256) {
      return fail("moved-to holder lost its buffer");
    }
  }

  if (mogs::MatHolder::liveAllocations() != baseline) {
    return fail("leak: live allocations did not return to baseline");
  }

  std::puts("mogs_mat_leak_test: PASS");
  return 0;
}
