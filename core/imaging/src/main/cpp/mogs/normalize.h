#pragma once

#include <string>

namespace mogs::normalize {

// Normalises one page image to an upright, EXIF-free JPEG (T-07a import).
//
// `cv::imread` applies the EXIF orientation; `reduced` selects the JPEG reduced-decode flag
// (1 = no reduction, 2/4/8 = IMREAD_REDUCED_COLOR_2/4/8). The caller chooses the flag from the
// header-declared size so an oversized JPEG never allocates its full-resolution pixels. If the
// decoded image is still above `max_pixels`, it is resized down uniformly. The output is written at
// JPEG quality 95. OpenCV writes no EXIF orientation, so the result is orientation 1.
//
// Throws std::invalid_argument/std::runtime_error on bad input; the JNI boundary translates it.
void normalizeFile(const std::string& source_path, const std::string& destination_path,
                   long long max_pixels, int reduced);

}  // namespace mogs::normalize
