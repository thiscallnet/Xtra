package com.github.andreyasadchy.xtra.model.video

import kotlinx.serialization.Serializable

@Serializable
data class MutedSegment(
    val duration: Int,
    val offset: Int,
)
