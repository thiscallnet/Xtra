package com.github.andreyasadchy.xtra.model.misc

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class STVEmoteSetResponse(
    val id: String? = null,
    val emotes: List<Emote>,
) {
    @Serializable
    class Emote(
        val id: String? = null,
        val name: String? = null,
        val flags: Int? = null,
        val data: Data? = null,
    )

    @Serializable
    class Data(
        val host: Host? = null,
        val animated: Boolean? = null,
        val state: List<String> = emptyList(),
    )

    @Serializable
    class Host(
        val url: String? = null,
        val files: List<File>? = null,
    )

    @Serializable
    class File(
        val name: String? = null,
        val format: String? = null,
        val width: Int? = null,
        val height: Int? = null,
        @SerialName("frame_count") val frameCount: Int? = null,
        @SerialName("static_name") val staticName: String? = null,
    )
}
