#pragma once

#include <memory>
#include <stdexcept>
#include <vector>

#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>

namespace mogs::dewarp {

// Fixed algorithm constants (docs/adr/005-dewarp-math.md). Not tunables.
// Mesh density: 2x per axis over the original 40x56, per the B1 decision in ADR 005 amendment
// 2026-12-04 (bilinear error scales ~h^2). One shared pair of constants for the whole port.
inline constexpr int kCoarseCols = 80;
inline constexpr int kCoarseRows = 112;
inline constexpr int kArcSamplesPerSegment = 32;
inline constexpr int kMinEdgePoints = 4;
inline constexpr int kMinSidePoints = 2;
inline constexpr int kMaxEdgePoints = 64;
inline constexpr double kMinSpacing = 1e-6;
inline constexpr double kSideEndpointTolerance = 1e-3;
inline constexpr int kMaxOutputSide = 20000;
inline constexpr long long kMaxOutputPixels = 80000000LL;
inline constexpr int kDefaultStripRows = 256;
inline constexpr int kMinStripRows = 64;
inline constexpr int kMaxStripRows = 1024;

enum class Aspect { kAuto, kA4, kLetter, kA5, kOriginal };
enum class Edge { kTop, kBottom, kLeft, kRight };

struct Point2d {
  double x = 0.0;
  double y = 0.0;
};

// Normalized [0,1] contour. `left`/`right` empty means ruled-only (straight sides).
struct Contour {
  std::vector<Point2d> top;
  std::vector<Point2d> bottom;
  std::vector<Point2d> left;
  std::vector<Point2d> right;
};

struct ImageSize {
  int width = 0;
  int height = 0;
};

struct OutputSize {
  int width = 0;
  int height = 0;
};

// Thrown for every rejected input; JNI maps it to IllegalArgumentException.
class DewarpError : public std::invalid_argument {
 public:
  using std::invalid_argument::invalid_argument;
};

struct DewarpStats {
  double total_ms = 0.0;
  std::vector<double> strip_ms;
};

// Coons-patch map from normalized page coordinates (u,v) to source image pixels.
//
// Construction validates the contour (point counts, monotonic ordering, spacing) and computes
// the output size. The object is immutable afterwards and safe to share between strips.
class Curve;

class Map {
 public:
  Map(const Contour& normalized, ImageSize image_size, Aspect aspect = Aspect::kAuto,
      int target_dpi = 0);
  ~Map();
  Map(const Map&) = delete;
  Map& operator=(const Map&) = delete;

  const OutputSize& output() const noexcept { return output_; }
  ImageSize imageSize() const noexcept { return image_size_; }
  const Contour& contour() const noexcept { return contour_; }
  bool ruledOnly() const noexcept { return ruled_only_; }

  // Minimum coarse-cell area divided by the mean coarse-cell area (ADR 005 amendment C1).
  // Non-positive cells are rejected at construction; a valid map has a ratio in (0, 1].
  double minCellAreaRatio() const noexcept { return min_cell_area_ratio_; }

  // Coons patch S(u, v) in image pixels. u/v are clamped to [0,1] by the edge curves.
  Point2d eval(double u, double v) const;

  // Arc-length parameterized boundary sample in image pixels (for tests and previews).
  Point2d boundarySample(Edge edge, double u) const;

 private:
  std::unique_ptr<Curve> top_;
  std::unique_ptr<Curve> bottom_;
  std::unique_ptr<Curve> left_;
  std::unique_ptr<Curve> right_;
  Point2d p00_{};
  Point2d p10_{};
  Point2d p01_{};
  Point2d p11_{};
  Contour contour_;
  ImageSize image_size_{};
  OutputSize output_{};
  bool ruled_only_ = false;
  double min_cell_area_ratio_ = 0.0;
};

// Owned map for API callers that want heap lifetime (JNI handle, benchmark).
std::unique_ptr<Map> makeMap(const Contour& normalized, ImageSize image_size, Aspect aspect,
                             int target_dpi = 0);

// Coarse 80x112 mesh in image pixels, row-major (kCoarseRows * kCoarseCols entries). Each node is
// the exact Coons evaluation used by dewarpStrips.
void buildCoarseMesh(const Map& map, std::vector<cv::Vec2d>& mesh);

// Fills `strip_map` (CV_32FC2, output width x strip height) for the strip whose first output row
// is `y0`, from the coarse mesh, exactly as dewarpStrips does. Exposed so tests can measure the
// bilinear-mesh interpolation error against the exact Map::eval (T-04b, amendment B1).
void buildStripMap(const Map& map, const std::vector<cv::Vec2d>& mesh, int y0, cv::Mat& strip_map);

// Remap `source` (CV_8UC3, BGR) into the flattened page strip by strip.
//
// At most one full-resolution source and one full-resolution destination are alive; the per-pixel
// CV_32FC2 map exists only for one strip at a time. `dest` is assigned a new CV_8UC3 image.
void dewarpStrips(const cv::Mat& source, cv::Mat& dest, const Map& map,
                  int strip_rows = kDefaultStripRows, int interpolation = cv::INTER_LINEAR,
                  DewarpStats* stats = nullptr);

}  // namespace mogs::dewarp
