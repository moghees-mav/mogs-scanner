package com.mogs.scanner.feature.camera.coords

/** An integer pixel size: a buffer, a crop or a view. */
data class SizePx(val width: Int, val height: Int) {
    init {
        require(width > 0) { "width must be positive, was $width" }
        require(height > 0) { "height must be positive, was $height" }
    }
}
