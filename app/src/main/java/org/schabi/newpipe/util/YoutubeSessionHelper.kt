package org.schabi.newpipe.util

import android.util.Log
import java.io.IOException
import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getVisionOsUserAgent
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType

/**
 * YouTube requires a poToken, which the extractor cannot provide, in a part of the sessions (i.e.
 * visitor data) of the client used by the extractor. The streaming URLs obtained in such a session
 * respond with HTTP 403 to every request for media after about the first minute, so the playback
 * stops there.
 *
 * Whether this happens depends on the session and the video, and stays the same for as long as the
 * session is used. The extractor starts a new session each time it extracts a stream, so
 * extracting the stream again usually gives streaming URLs which work until the end.
 */
object YoutubeSessionHelper {
    private val TAG = YoutubeSessionHelper::class.java.simpleName

    /**
     * How often to extract a stream at most. About a third of the sessions are rejected for the
     * videos affected the most, and each extraction takes around a second.
     */
    private const val MAX_ATTEMPTS = 4

    /** Rejected sessions can still fetch this much of a video. */
    private const val ALWAYS_AVAILABLE_SECONDS = 60

    private const val HTTP_FORBIDDEN = 403

    // the body which YouTube's clients (and YoutubeHttpDataSource) send to streaming URLs
    private val POST_BODY = byteArrayOf(0x78, 0)

    /**
     * Extracts a stream like [StreamInfo.getInfo], but on YouTube does it again if the streaming
     * URLs do not work until the end of the video.
     *
     * @return the stream info, whose streaming URLs may still be rejected if no attempt gave better
     * ones, since the beginning of the video can be played nevertheless
     */
    @JvmStatic
    @Throws(IOException::class, ExtractionException::class)
    fun getStreamInfo(service: StreamingService, url: String): StreamInfo {
        var info = StreamInfo.getInfo(service, url)
        for (attempt in 1..MAX_ATTEMPTS) {
            if (!isSessionRejected(info)) {
                break
            }
            Log.w(TAG, "Streaming URLs of $url are rejected, attempt $attempt of $MAX_ATTEMPTS")
            if (attempt < MAX_ATTEMPTS) {
                info = try {
                    StreamInfo.getInfo(service, url)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not extract $url again", e)
                    break
                }
            }
        }
        return info
    }

    /**
     * Fetches the last byte of a stream of the video, which is enough to know whether the session
     * is rejected, since that affects all streams of a video alike.
     */
    private fun isSessionRejected(info: StreamInfo): Boolean {
        if (info.serviceId != ServiceList.YouTube.serviceId ||
            info.streamType != StreamType.VIDEO_STREAM ||
            info.duration <= ALWAYS_AVAILABLE_SECONDS
        ) {
            return false
        }

        val stream = (info.audioStreams + info.videoOnlyStreams).firstOrNull {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                (it.itagItem?.contentLength ?: 0) > 0
        } ?: return false
        val lastByte = stream.itagItem!!.contentLength - 1

        return try {
            DownloaderImpl.getInstance().post(
                "${stream.content}&range=$lastByte-$lastByte",
                mapOf("User-Agent" to listOf(getVisionOsUserAgent(null))),
                POST_BODY
            ).responseCode() == HTTP_FORBIDDEN
        } catch (e: Exception) {
            // let the player find out whether the streaming URLs work
            Log.w(TAG, "Could not check the streaming URLs of ${info.url}", e)
            false
        }
    }
}
