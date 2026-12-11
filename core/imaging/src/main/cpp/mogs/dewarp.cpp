#include "mogs/dewarp.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <limits>
#include <string>
#include <utility>
#include <vector>

#include <opencv2/imgproc.hpp>

namespace mogs::dewarp {
namespace {

constexpr double kEpsilon = 1e-9;
constexpr double kMmPerInch = 25.4;

// Python's round() is round-half-to-even; std::nearbyint with the default rounding mode is the
// same rule. Using std::llround here would make the C++ output size differ from the reference on
// exact .5 lengths, which the parity fixtures would then chase forever.
int pythonRound(double value) { return static_cast<int>(std::nearbyint(value)); }

double chord(const Point2d& a, const Point2d& b) { return std::hypot(b.x - a.x, b.y - a.y); }

void requireFinite(const std::vector<Point2d>& points, const std::string& name) {
  for (const Point2d& point : points) {
    if (!std::isfinite(point.x) || !std::isfinite(point.y)) {
      throw DewarpError(name + ": contains a non-finite coordinate");
    }
  }
}

// Strict forward progress when projected onto the edge's chord direction. This accepts pages
// rotated past 45 degrees (an edge need not be monotonic in x or y) and rejects backtracking /
// self-loops. The 1e-6 duplicate guard is preserved on the projected spacing.
void validateChordMonotonic(const std::vector<Point2d>& points, const std::string& name) {
  const Point2d chord{points.back().x - points.front().x, points.back().y - points.front().y};
  const double length = std::hypot(chord.x, chord.y);
  if (!(length >= kMinSpacing)) {
    throw DewarpError(name + ": first and last points coincide");
  }
  const Point2d direction{chord.x / length, chord.y / length};
  double previous = points.front().x * direction.x + points.front().y * direction.y;
  for (std::size_t i = 1; i < points.size(); ++i) {
    const double current = points[i].x * direction.x + points[i].y * direction.y;
    const double delta = current - previous;
    if (delta <= 0.0) {
      throw DewarpError(name + ": points must advance strictly along the edge chord direction");
    }
    if (delta < kMinSpacing) {
      throw DewarpError(name + ": consecutive points are closer than 1e-6 normalized");
    }
    previous = current;
  }
}

void validateEdgePointCount(const std::vector<Point2d>& points, const std::string& name,
                            int min_points) {
  if (static_cast<int>(points.size()) < min_points) {
    throw DewarpError(name + ": needs at least " + std::to_string(min_points) + " points, got " +
                      std::to_string(points.size()));
  }
  if (static_cast<int>(points.size()) > kMaxEdgePoints) {
    throw DewarpError(name + ": has " + std::to_string(points.size()) + " points, maximum is " +
                      std::to_string(kMaxEdgePoints));
  }
}

void validateEdge(const std::vector<Point2d>& points, const std::string& name, int min_points) {
  validateEdgePointCount(points, name, min_points);
  requireFinite(points, name);
  validateChordMonotonic(points, name);
}

// Side endpoints are shared with the touching top/bottom corners. Snap only rounding-level
// differences; a larger mismatch is a contour-consistency error, not something to overwrite.
void snapSideEndpoints(std::vector<Point2d>& side, const Point2d& first_corner,
                       const Point2d& last_corner, const std::string& name) {
  if (chord(side.front(), first_corner) > kSideEndpointTolerance) {
    throw DewarpError(name + ": first endpoint is not within 1e-3 of its corner");
  }
  if (chord(side.back(), last_corner) > kSideEndpointTolerance) {
    throw DewarpError(name + ": last endpoint is not within 1e-3 of its corner");
  }
  side.front() = first_corner;
  side.back() = last_corner;
}

OutputSize clampOutput(int width, int height) {
  if (width < 2 || width > kMaxOutputSide) {
    throw DewarpError("output width " + std::to_string(width) + " outside [2, " +
                      std::to_string(kMaxOutputSide) + "]");
  }
  if (height < 2 || height > kMaxOutputSide) {
    throw DewarpError("output height " + std::to_string(height) + " outside [2, " +
                      std::to_string(kMaxOutputSide) + "]");
  }
  const long long pixels = static_cast<long long>(width) * static_cast<long long>(height);
  if (pixels > kMaxOutputPixels) {
    throw DewarpError("output " + std::to_string(width) + "x" + std::to_string(height) +
                      " exceeds 80000000 pixels");
  }
  return OutputSize{width, height};
}

OutputSize computeOutputSize(double top_length, double bottom_length, double left_length,
                             double right_length, Aspect aspect, int target_dpi) {
  if (target_dpi < 0) {
    throw DewarpError("target_dpi must be >= 0");
  }
  const double measured_width = std::max(top_length, bottom_length);
  const double measured_height = 0.5 * (left_length + right_length);
  if (!(measured_width > 0.0) || !(measured_height > 0.0) ||
      !std::isfinite(measured_width) || !std::isfinite(measured_height)) {
    throw DewarpError("measured page has zero or non-finite extent");
  }
  // Validate the doubles before pythonRound/static_cast<int>: converting an out-of-range double is
  // undefined behaviour. The output is round(value)+1, so the largest legal measurement is one less
  // than the side limit.
  const double max_measured = static_cast<double>(kMaxOutputSide - 1);
  if (measured_width > max_measured || measured_height > max_measured) {
    throw DewarpError("measured page extent exceeds the output-side limit");
  }

  if (aspect == Aspect::kAuto || aspect == Aspect::kOriginal) {
    return clampOutput(pythonRound(measured_width) + 1, pythonRound(measured_height) + 1);
  }

  double short_mm = 0.0;
  double long_mm = 0.0;
  switch (aspect) {
    case Aspect::kA4:
      short_mm = 210.0;
      long_mm = 297.0;
      break;
    case Aspect::kLetter:
      short_mm = 215.9;
      long_mm = 279.4;
      break;
    case Aspect::kA5:
      short_mm = 148.0;
      long_mm = 210.0;
      break;
    case Aspect::kAuto:
    case Aspect::kOriginal:
      break;
  }

  const bool portrait = measured_height >= measured_width;
  if (target_dpi > 0) {
    const int short_px = pythonRound(short_mm / kMmPerInch * target_dpi);
    const int long_px = pythonRound(long_mm / kMmPerInch * target_dpi);
    return portrait ? clampOutput(short_px, long_px) : clampOutput(long_px, short_px);
  }

  const int short_px =
      pythonRound(std::min(measured_width, measured_height)) + 1;
  const int long_px = pythonRound(static_cast<double>(short_px) * long_mm / short_mm);
  return portrait ? clampOutput(short_px, long_px) : clampOutput(long_px, short_px);
}

}  // namespace

// Abstract boundary curve, referenced by Map through a forward declaration in the header.
class Curve {
 public:
  virtual ~Curve() = default;
  virtual double length() const = 0;
  virtual Point2d eval(double u) const = 0;
};

namespace {

class SplineCurve final : public Curve {
 public:
  SplineCurve(const std::vector<Point2d>& points, const std::string& name)
      : n_(static_cast<int>(points.size())) {
    const Point2d& first = points[0];
    const Point2d& second = points[1];
    const Point2d& last = points[n_ - 1];
    const Point2d& before_last = points[n_ - 2];
    padded_.reserve(static_cast<std::size_t>(n_) + 2);
    padded_.push_back(Point2d{2.0 * first.x - second.x, 2.0 * first.y - second.y});
    padded_.insert(padded_.end(), points.begin(), points.end());
    padded_.push_back(Point2d{2.0 * last.x - before_last.x, 2.0 * last.y - before_last.y});

    knots_.resize(static_cast<std::size_t>(n_ - 1));
    for (int i = 0; i < n_ - 1; ++i) {
      const Point2d& p0 = padded_[static_cast<std::size_t>(i)];
      const Point2d& p1 = padded_[static_cast<std::size_t>(i + 1)];
      const Point2d& p2 = padded_[static_cast<std::size_t>(i + 2)];
      const Point2d& p3 = padded_[static_cast<std::size_t>(i + 3)];
      const double t0 = 0.0;
      const double t1 = t0 + knotChord(p0, p1);
      const double t2 = t1 + knotChord(p1, p2);
      const double t3 = t2 + knotChord(p2, p3);
      knots_[static_cast<std::size_t>(i)] = std::array<double, 4>{t0, t1, t2, t3};
    }

    const int samples = kArcSamplesPerSegment * (n_ - 1) + 1;
    xi_.resize(static_cast<std::size_t>(samples));
    s_.resize(static_cast<std::size_t>(samples));
    for (int k = 0; k < samples; ++k) {
      xi_[static_cast<std::size_t>(k)] =
          static_cast<double>(k) / static_cast<double>(samples - 1);
    }
    s_[0] = 0.0;
    Point2d previous = evalParam(xi_[0]);
    for (int k = 1; k < samples; ++k) {
      const Point2d current = evalParam(xi_[static_cast<std::size_t>(k)]);
      s_[static_cast<std::size_t>(k)] =
          s_[static_cast<std::size_t>(k - 1)] + chord(previous, current);
      previous = current;
    }
    length_ = s_.back();
    if (!std::isfinite(length_) || length_ <= kMinSpacing) {
      throw DewarpError(name + ": edge has zero length");
    }
  }

  double length() const override { return length_; }

  Point2d eval(double u) const override {
    const double clamped = std::clamp(u, 0.0, 1.0);
    const double lambda = clamped * length_;
    const auto upper = std::upper_bound(s_.begin(), s_.end(), lambda);
    int index = static_cast<int>(upper - s_.begin()) - 1;
    index = std::clamp(index, 0, static_cast<int>(s_.size()) - 2);
    double span = s_[static_cast<std::size_t>(index) + 1] - s_[static_cast<std::size_t>(index)];
    if (!(span > 0.0)) {
      span = 1.0;
    }
    const double fraction =
        (lambda - s_[static_cast<std::size_t>(index)]) / span;
    const double xi = xi_[static_cast<std::size_t>(index)] +
                      fraction * (xi_[static_cast<std::size_t>(index) + 1] -
                                  xi_[static_cast<std::size_t>(index)]);
    return evalParam(xi);
  }

 private:
  static double knotChord(const Point2d& a, const Point2d& b) {
    return std::pow(std::max(chord(a, b), kEpsilon), 0.5);
  }

  Point2d evalParam(double xi) const {
    const double scaled = xi * static_cast<double>(n_ - 1);
    int segment = static_cast<int>(std::floor(scaled));
    segment = std::clamp(segment, 0, n_ - 2);
    const double local = std::clamp(scaled - static_cast<double>(segment), 0.0, 1.0);

    const std::array<double, 4>& knot = knots_[static_cast<std::size_t>(segment)];
    const double t0 = knot[0];
    const double t1 = knot[1];
    const double t2 = knot[2];
    const double t3 = knot[3];
    const double t = t1 + local * (t2 - t1);

    const Point2d& p0 = padded_[static_cast<std::size_t>(segment)];
    const Point2d& p1 = padded_[static_cast<std::size_t>(segment) + 1];
    const Point2d& p2 = padded_[static_cast<std::size_t>(segment) + 2];
    const Point2d& p3 = padded_[static_cast<std::size_t>(segment) + 3];

    const auto blend = [](const Point2d& a, const Point2d& b, double wa, double wb,
                          double denominator) {
      return Point2d{(wa * a.x + wb * b.x) / denominator, (wa * a.y + wb * b.y) / denominator};
    };

    const Point2d a1 = blend(p0, p1, t1 - t, t - t0, t1 - t0);
    const Point2d a2 = blend(p1, p2, t2 - t, t - t1, t2 - t1);
    const Point2d a3 = blend(p2, p3, t3 - t, t - t2, t3 - t2);
    const Point2d b1 = blend(a1, a2, t2 - t, t - t0, t2 - t0);
    const Point2d b2 = blend(a2, a3, t3 - t, t - t1, t3 - t1);
    return blend(b1, b2, t2 - t, t - t1, t2 - t1);
  }

  std::vector<Point2d> padded_;
  std::vector<std::array<double, 4>> knots_;
  std::vector<double> xi_;
  std::vector<double> s_;
  int n_ = 0;
  double length_ = 0.0;
};

class LineCurve final : public Curve {
 public:
  LineCurve(const Point2d& start, const Point2d& end, const std::string& name)
      : start_(start), end_(end), length_(chord(start, end)) {
    if (!(length_ > kMinSpacing)) {
      throw DewarpError(name + ": edge has zero length");
    }
  }

  double length() const override { return length_; }

  Point2d eval(double u) const override {
    const double t = std::clamp(u, 0.0, 1.0);
    return Point2d{start_.x + t * (end_.x - start_.x), start_.y + t * (end_.y - start_.y)};
  }

 private:
  Point2d start_;
  Point2d end_;
  double length_ = 0.0;
};

std::vector<Point2d> scalePoints(const std::vector<Point2d>& points, double width,
                                 double height) {
  std::vector<Point2d> scaled;
  scaled.reserve(points.size());
  for (const Point2d& point : points) {
    scaled.push_back(Point2d{point.x * width, point.y * height});
  }
  return scaled;
}

}  // namespace

Map::Map(const Contour& normalized, ImageSize image_size, Aspect aspect, int target_dpi) {
  if (image_size.width < 2 || image_size.height < 2) {
    throw DewarpError("image size is too small");
  }
  image_size_ = image_size;
  contour_ = normalized;

  validateEdge(contour_.top, "top", kMinEdgePoints);
  validateEdge(contour_.bottom, "bottom", kMinEdgePoints);

  if (!contour_.left.empty()) {
    validateEdgePointCount(contour_.left, "left", kMinSidePoints);
    requireFinite(contour_.left, "left");
    snapSideEndpoints(contour_.left, contour_.top.front(), contour_.bottom.front(), "left");
    validateChordMonotonic(contour_.left, "left");
  }
  if (!contour_.right.empty()) {
    validateEdgePointCount(contour_.right, "right", kMinSidePoints);
    requireFinite(contour_.right, "right");
    snapSideEndpoints(contour_.right, contour_.top.back(), contour_.bottom.back(), "right");
    validateChordMonotonic(contour_.right, "right");
  }

  const double width = static_cast<double>(image_size.width);
  const double height = static_cast<double>(image_size.height);
  const std::vector<Point2d> top_px = scalePoints(contour_.top, width, height);
  const std::vector<Point2d> bottom_px = scalePoints(contour_.bottom, width, height);

  p00_ = top_px.front();
  p10_ = top_px.back();
  p01_ = bottom_px.front();
  p11_ = bottom_px.back();

  top_ = std::make_unique<SplineCurve>(top_px, "top");
  bottom_ = std::make_unique<SplineCurve>(bottom_px, "bottom");
  ruled_only_ = contour_.left.empty() && contour_.right.empty();
  if (contour_.left.empty()) {
    left_ = std::make_unique<LineCurve>(p00_, p01_, "left");
  } else {
    left_ = std::make_unique<SplineCurve>(scalePoints(contour_.left, width, height), "left");
  }
  if (contour_.right.empty()) {
    right_ = std::make_unique<LineCurve>(p10_, p11_, "right");
  } else {
    right_ = std::make_unique<SplineCurve>(scalePoints(contour_.right, width, height), "right");
  }

  output_ = computeOutputSize(top_->length(), bottom_->length(), left_->length(), right_->length(),
                              aspect, target_dpi);

  // Fold-over check (ADR 005 amendment C1): every coarse cell must keep the same (positive)
  // orientation. A folded page still renders, so it must be rejected here rather than later.
  std::vector<cv::Vec2d> mesh;
  buildCoarseMesh(*this, mesh);
  double min_area = std::numeric_limits<double>::infinity();
  double area_sum = 0.0;
  for (int row = 0; row < kCoarseRows - 1; ++row) {
    for (int col = 0; col < kCoarseCols - 1; ++col) {
      const cv::Vec2d& a = mesh[static_cast<std::size_t>(row) * kCoarseCols + col];
      const cv::Vec2d& b = mesh[static_cast<std::size_t>(row) * kCoarseCols + col + 1];
      const cv::Vec2d& c = mesh[static_cast<std::size_t>(row + 1) * kCoarseCols + col + 1];
      const cv::Vec2d& d = mesh[static_cast<std::size_t>(row + 1) * kCoarseCols + col];
      const auto cross = [](const cv::Vec2d& p, const cv::Vec2d& q) {
        return p[0] * q[1] - q[0] * p[1];
      };
      const double area =
          0.5 * (cross(a, b) + cross(b, c) + cross(c, d) + cross(d, a));
      if (!(area > 0.0)) {
        throw DewarpError("coarse mesh folds over: a cell has non-positive signed area");
      }
      min_area = std::min(min_area, area);
      area_sum += area;
    }
  }
  const double mean_area = area_sum / static_cast<double>((kCoarseRows - 1) * (kCoarseCols - 1));
  min_cell_area_ratio_ = min_area / mean_area;
}

Map::~Map() = default;

Point2d Map::eval(double u, double v) const {
  const Point2d top = top_->eval(u);
  const Point2d bottom = bottom_->eval(u);
  const Point2d left = left_->eval(v);
  const Point2d right = right_->eval(v);
  const double cu = 1.0 - u;
  const double cv = 1.0 - v;
  Point2d result;
  result.x = cv * top.x + v * bottom.x + cu * left.x + u * right.x -
             (cu * cv * p00_.x + u * cv * p10_.x + cu * v * p01_.x + u * v * p11_.x);
  result.y = cv * top.y + v * bottom.y + cu * left.y + u * right.y -
             (cu * cv * p00_.y + u * cv * p10_.y + cu * v * p01_.y + u * v * p11_.y);
  return result;
}

Point2d Map::boundarySample(Edge edge, double u) const {
  switch (edge) {
    case Edge::kTop:
      return top_->eval(u);
    case Edge::kBottom:
      return bottom_->eval(u);
    case Edge::kLeft:
      return left_->eval(u);
    case Edge::kRight:
      return right_->eval(u);
  }
  throw DewarpError("unknown edge");
}

std::unique_ptr<Map> makeMap(const Contour& normalized, ImageSize image_size, Aspect aspect,
                             int target_dpi) {
  return std::make_unique<Map>(normalized, image_size, aspect, target_dpi);
}

void buildCoarseMesh(const Map& map, std::vector<cv::Vec2d>& mesh) {
  mesh.resize(static_cast<std::size_t>(kCoarseRows) * kCoarseCols);
  for (int row = 0; row < kCoarseRows; ++row) {
    const double v = static_cast<double>(row) / static_cast<double>(kCoarseRows - 1);
    for (int col = 0; col < kCoarseCols; ++col) {
      const double u = static_cast<double>(col) / static_cast<double>(kCoarseCols - 1);
      const Point2d point = map.eval(u, v);
      mesh[static_cast<std::size_t>(row) * kCoarseCols + col] = cv::Vec2d(point.x, point.y);
    }
  }
}

void buildStripMap(const Map& map, const std::vector<cv::Vec2d>& mesh, int y0,
                   cv::Mat& strip_map) {
  const OutputSize output = map.output();
  if (mesh.size() != static_cast<std::size_t>(kCoarseRows) * kCoarseCols) {
    throw DewarpError("coarse mesh has the wrong size");
  }
  if (strip_map.type() != CV_32FC2 || strip_map.cols != output.width) {
    throw DewarpError("strip map must be CV_32FC2 with the map's output width");
  }
  if (y0 < 0 || strip_map.rows <= 0 || y0 + strip_map.rows > output.height) {
    throw DewarpError("strip rows are outside the output image");
  }

  std::vector<int> column_index(static_cast<std::size_t>(output.width));
  std::vector<double> column_fraction(static_cast<std::size_t>(output.width));
  for (int x = 0; x < output.width; ++x) {
    const double gx = static_cast<double>(x) / static_cast<double>(output.width - 1) *
                      static_cast<double>(kCoarseCols - 1);
    int index = static_cast<int>(std::floor(gx));
    index = std::min(index, kCoarseCols - 2);
    column_index[static_cast<std::size_t>(x)] = index;
    column_fraction[static_cast<std::size_t>(x)] = gx - static_cast<double>(index);
  }

  for (int row = 0; row < strip_map.rows; ++row) {
    const int y = y0 + row;
    const double gy = static_cast<double>(y) / static_cast<double>(output.height - 1) *
                      static_cast<double>(kCoarseRows - 1);
    int row_index = static_cast<int>(std::floor(gy));
    row_index = std::min(row_index, kCoarseRows - 2);
    const double row_fraction = gy - static_cast<double>(row_index);

    const cv::Vec2d* upper = mesh.data() + static_cast<std::size_t>(row_index) * kCoarseCols;
    const cv::Vec2d* lower = mesh.data() + static_cast<std::size_t>(row_index + 1) * kCoarseCols;
    cv::Vec2f* output_row = strip_map.ptr<cv::Vec2f>(row);
    for (int x = 0; x < output.width; ++x) {
      const int index = column_index[static_cast<std::size_t>(x)];
      const double fraction = column_fraction[static_cast<std::size_t>(x)];
      const cv::Vec2d& m00 = upper[index];
      const cv::Vec2d& m10 = upper[index + 1];
      const cv::Vec2d& m01 = lower[index];
      const cv::Vec2d& m11 = lower[index + 1];
      const double top_x = m00[0] + fraction * (m10[0] - m00[0]);
      const double top_y = m00[1] + fraction * (m10[1] - m00[1]);
      const double bottom_x = m01[0] + fraction * (m11[0] - m01[0]);
      const double bottom_y = m01[1] + fraction * (m11[1] - m01[1]);
      const double source_x = top_x + row_fraction * (bottom_x - top_x);
      const double source_y = top_y + row_fraction * (bottom_y - top_y);
      output_row[x] = cv::Vec2f(static_cast<float>(source_x), static_cast<float>(source_y));
    }
  }
}

void dewarpStrips(const cv::Mat& source, cv::Mat& dest, const Map& map, int strip_rows,
                  int interpolation, DewarpStats* stats) {
  if (strip_rows < kMinStripRows || strip_rows > kMaxStripRows) {
    throw DewarpError("strip_rows outside [64, 1024]");
  }
  if (interpolation != cv::INTER_LINEAR && interpolation != cv::INTER_CUBIC) {
    throw DewarpError("interpolation must be INTER_LINEAR or INTER_CUBIC");
  }
  if (source.empty() || source.type() != CV_8UC3) {
    throw DewarpError("source must be a non-empty CV_8UC3 image");
  }
  const ImageSize expected = map.imageSize();
  if (source.cols != expected.width || source.rows != expected.height) {
    throw DewarpError("source size does not match the map's image size");
  }

  const auto start = std::chrono::steady_clock::now();
  const OutputSize output = map.output();
  cv::Mat destination(output.height, output.width, CV_8UC3);

  std::vector<cv::Vec2d> mesh;
  buildCoarseMesh(map, mesh);

  if (stats != nullptr) {
    stats->strip_ms.clear();
  }
  for (int y0 = 0; y0 < output.height; y0 += strip_rows) {
    const auto strip_start = std::chrono::steady_clock::now();
    const int y1 = std::min(output.height, y0 + strip_rows);
    const int strip_height = y1 - y0;

    cv::Mat strip_map(strip_height, output.width, CV_32FC2);
    buildStripMap(map, mesh, y0, strip_map);

    cv::Mat strip;
    cv::remap(source, strip, strip_map, cv::noArray(), interpolation, cv::BORDER_REPLICATE);
    strip.copyTo(destination.rowRange(y0, y1));

    if (stats != nullptr) {
      const auto strip_end = std::chrono::steady_clock::now();
      stats->strip_ms.push_back(
          std::chrono::duration<double, std::milli>(strip_end - strip_start).count());
    }
  }

  dest = destination;
  if (stats != nullptr) {
    const auto end = std::chrono::steady_clock::now();
    stats->total_ms = std::chrono::duration<double, std::milli>(end - start).count();
  }
}

}  // namespace mogs::dewarp
