package com.cleantube.app.data

/** One downloadable file of a video. */
data class StreamOption(
    val itag: Int,
    val label: String,
    val audioOnly: Boolean,
    val ext: String,
    val mime: String,
    val size: Long,
    val url: String,
    val userAgent: String,
    /** For "merge" options: a second file (the sound) that is joined with [url] (the picture) after download. */
    val audioUrl: String = "",
    val audioSize: Long = 0,
    /** User-Agent for [audioUrl]; empty = same as [userAgent]. */
    val audioUserAgent: String = "",
    val merge: Boolean = false
)

/** One selectable sound track (another language or bitrate). [DEFAULT] means "the one that comes with the picture". */
data class AudioSource(val label: String, val url: String, val userAgent: String) {
    companion object {
        val DEFAULT = AudioSource("Default", "", "")
    }
}

/** One caption language (WebVTT file). */
data class SubtitleTrack(val label: String, val lang: String, val url: String, val auto: Boolean)

/** Things the settings card offers that the quick stream lookup doesn't carry. */
data class StreamExtras(val audio: List<AudioSource>, val subtitles: List<SubtitleTrack>)

/** [hlsUrl] is set for live streams (no plain files exist for them); empty otherwise. */
data class StreamInfo(val title: String, val options: List<StreamOption>, val hlsUrl: String = "")

/**
 * Gets direct media links through the NewPipe engine ([Np]).
 *
 * There used to be a second, built-in method that asked YouTube as the ANDROID / IOS / VR apps. It was removed:
 * NewPipeExtractor 0.27 dropped the ANDROID and IOS clients because their links now need a token nobody can
 * generate, so those links could be listed but then failed while playing or downloading.
 */
object Streams {

    private val blockRegex = Regex(
        "not a bot|unusual traffic|captcha|too many requests|HTTP 429|temporarily blocked|IP.{0,30}blocked|blocked.{0,30}IP",
        RegexOption.IGNORE_CASE
    )

    /** True when [msg] looks like YouTube refusing this network / IP (bot check, captcha, rate limit). */
    fun isBlock(msg: String?): Boolean = !msg.isNullOrEmpty() && blockRegex.containsMatchIn(msg)

    fun blockMessage(original: String?): String {
        val o = original.orEmpty()
        if (o.startsWith("YouTube said:")) return o   // already wrapped
        return blockText(o)
    }

    private fun blockText(original: String): String =
        "YouTube said: ${original.take(300)}\n\n" +
            "Your network looks temporarily blocked (bot check / too many requests). " +
            "Wait a few minutes or switch between Wi-Fi and mobile data, then retry."

    suspend fun fetch(videoId: String): StreamInfo = try {
        Np.fetch(videoId)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        val problem = e.message ?: e.javaClass.simpleName
        throw ApiException(
            ApiException.Kind.OTHER,
            if (isBlock(problem)) blockMessage(problem) else "NewPipe engine: $problem"
        )
    }
}
