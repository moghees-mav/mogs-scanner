package com.mogs.scanner.feature.editor.model

import android.graphics.PointF
import com.mogs.scanner.core.model.PageContour

/** Boundary between the pure editor types and the storage model's `PointF` contour. */
object EditorContourMappings {

    fun PageContour.toEditorContour(): EditorContour = EditorContour(
        top = top.map { EditorPoint(it.x.toDouble(), it.y.toDouble()) },
        bottom = bottom.map { EditorPoint(it.x.toDouble(), it.y.toDouble()) },
    )

    fun EditorContour.toPageContour(): PageContour = PageContour(
        top = top.map { PointF(it.x.toFloat(), it.y.toFloat()) },
        bottom = bottom.map { PointF(it.x.toFloat(), it.y.toFloat()) },
    )
}
