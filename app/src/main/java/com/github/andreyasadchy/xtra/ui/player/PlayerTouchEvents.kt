package com.github.andreyasadchy.xtra.ui.player

import android.view.MotionEvent
import android.view.VelocityTracker

internal fun VelocityTracker.addTranslatedMovement(event: MotionEvent, x: Float, y: Float) {
    val sample = MotionEvent.obtain(event.downTime, event.eventTime, event.action, x, y, event.metaState)
    try {
        addMovement(sample)
    } finally {
        sample.recycle()
    }
}

/** Dispatch synchronously. Only the copy belongs to the player. */
internal inline fun MotionEvent.withCancelCopy(dispatch: (MotionEvent) -> Unit) {
    val cancel = MotionEvent.obtain(this)
    try {
        cancel.action = MotionEvent.ACTION_CANCEL
        dispatch(cancel)
    } finally {
        cancel.recycle()
    }
}
