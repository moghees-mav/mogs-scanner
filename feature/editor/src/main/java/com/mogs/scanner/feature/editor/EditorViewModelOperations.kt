package com.mogs.scanner.feature.editor

import com.mogs.scanner.feature.editor.model.EditorEdge
import com.mogs.scanner.feature.editor.model.EditorHandle
import com.mogs.scanner.feature.editor.model.EditorPoint
import com.mogs.scanner.feature.editor.model.delete
import com.mogs.scanner.feature.editor.model.insert
import com.mogs.scanner.feature.editor.model.nudge
import com.mogs.scanner.feature.editor.model.redo
import com.mogs.scanner.feature.editor.model.reset
import com.mogs.scanner.feature.editor.model.select
import com.mogs.scanner.feature.editor.model.setPairLock
import com.mogs.scanner.feature.editor.model.undo

fun EditorViewModel.beginDrag(handle: EditorHandle) {
    if (editor.beginDrag(handle)) publish()
}

fun EditorViewModel.dragTo(target: EditorPoint) {
    editor.dragTo(target)
    publish()
}

fun EditorViewModel.endDrag() {
    if (editor.endDrag()) persistAndValidate() else publish()
}

fun EditorViewModel.insert(edge: EditorEdge, point: EditorPoint) {
    if (editor.insert(edge, point) != null) persistAndValidate() else publish()
}

fun EditorViewModel.delete(handle: EditorHandle) {
    if (editor.delete(handle)) persistAndValidate() else publish()
}

fun EditorViewModel.nudge(handle: EditorHandle, deltaXPixels: Double, deltaYPixels: Double) {
    val bitmap = mutableState.value.proxy
    if (bitmap != null) {
        val deltaX = deltaXPixels / bitmap.width
        val deltaY = deltaYPixels / bitmap.height
        if (editor.nudge(handle, deltaX, deltaY)) persistAndValidate() else publish()
    }
}

fun EditorViewModel.select(handle: EditorHandle?) {
    editor.select(handle)
    publish()
}

fun EditorViewModel.togglePairLock() {
    editor.setPairLock(!editor.pairLock)
    publish()
}

fun EditorViewModel.undo() {
    if (editor.undo()) persistAndValidate() else publish()
}

fun EditorViewModel.redo() {
    if (editor.redo()) persistAndValidate() else publish()
}

fun EditorViewModel.reset() {
    editor.reset()
    persistAndValidate()
}


