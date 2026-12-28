package com.github.andreyasadchy.xtra.ui.player

/** Counts real dequeue attempts on the playback thread, independent of async notifications. */
internal class CodecPollSamples {
    private var inputPolls = 0
    private var inputEmpty = 0
    private var outputPolls = 0
    private var outputEmpty = 0
    private var outputBuffers = 0
    private var queued = 0
    private var immediate = 0
    private var discards = 0
    private var emptyOnlyPasses = 0
    private var sawEmpty = false
    private var otherWork = false

    fun begin() {
        sawEmpty = false
        otherWork = false
    }

    fun input(empty: Boolean) {
        inputPolls++
        if (empty) {
            inputEmpty++
            sawEmpty = true
        } else otherWork = true
    }

    fun output(empty: Boolean, buffer: Boolean) {
        outputPolls++
        if (buffer) outputBuffers++
        if (empty) {
            outputEmpty++
            sawEmpty = true
        } else otherWork = true // Includes format changes.
    }

    fun queue() {
        queued++
        otherWork = true
    }

    fun release(render: Boolean) {
        if (render) immediate++ else discards++
        otherWork = true
    }

    fun excludePass() {
        otherWork = true
    }

    fun end() {
        if (sawEmpty && !otherWork) emptyOnlyPasses++
    }

    fun report() = "inputPolls=$inputPolls inputEmpty=$inputEmpty queued=$queued " +
        "outputPolls=$outputPolls outputEmpty=$outputEmpty outputBuffers=$outputBuffers " +
        "immediate=$immediate discards=$discards emptyOnlyPasses=$emptyOnlyPasses"
}
