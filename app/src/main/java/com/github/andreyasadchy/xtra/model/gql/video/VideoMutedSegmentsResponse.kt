package com.github.andreyasadchy.xtra.model.gql.video

import com.github.andreyasadchy.xtra.model.gql.Error
import com.github.andreyasadchy.xtra.model.video.MutedSegment
import kotlinx.serialization.Serializable

@Serializable
class VideoMutedSegmentsResponse(
    val errors: List<Error>? = null,
    val data: Data? = null,
) {
    @Serializable
    class Data(
        val video: Video? = null,
    )

    @Serializable
    class Video(
        val id: String? = null,
        val muteInfo: MuteInfo? = null,
    )

    @Serializable
    class MuteInfo(
        val mutedSegmentConnection: MutedSegmentConnection? = null,
    )

    @Serializable
    class MutedSegmentConnection(
        val nodes: List<MutedSegment>? = null,
    )
}
