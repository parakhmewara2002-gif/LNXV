package com.lnxv.player.playback.engine

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException

/**
 * YouTube's googlevideo CDN now mints most stream URLs with an `rqh=1` marker. Those URLs answer
 * **403** to a request that has no `Range` header (and to an open-ended `Range: bytes=0-`); only a
 * *bounded* range is accepted. ExoPlayer's progressive loader opens such streams without a Range
 * and then reads to EOF, which is exactly the shape the CDN rejects - visible in the app as
 * "The server rejected the request".
 *
 * This wrapper converts every googlevideo open into a bounded chunk request and hides the chunk
 * boundaries from ExoPlayer by transparently re-opening at the next offset, so the loader still sees
 * one continuous stream. Non-YouTube URLs pass straight through untouched.
 */
class GooglevideoRangeDataSourceFactory(
    private val delegateFactory: HttpDataSource.Factory
) : HttpDataSource.Factory {

    override fun createDataSource(): HttpDataSource =
        GooglevideoRangeDataSource(delegateFactory.createDataSource())

    override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory {
        delegateFactory.setDefaultRequestProperties(defaultRequestProperties)
        return this
    }
}

private class GooglevideoRangeDataSource(
    private val delegate: HttpDataSource
) : HttpDataSource {

    private var spec: DataSpec? = null
    private var position = 0L
    /** Absolute (exclusive) end the caller asked for; [Long.MAX_VALUE] means "until the end of the file". */
    private var endExclusive = Long.MAX_VALUE
    /** Absolute (exclusive) end of the chunk currently open in [delegate]. */
    private var chunkEndExclusive = 0L
    /** Total size of the remote file, [C.LENGTH_UNSET] while unknown. */
    private var totalLength = C.LENGTH_UNSET.toLong()
    private var chunked = false
    private var active = false

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        position = dataSpec.position
        endExclusive = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            Long.MAX_VALUE
        } else {
            dataSpec.position + dataSpec.length
        }
        val googlevideo = isGooglevideo(dataSpec.uri)
        val ua = if (googlevideo) {
            com.lnxv.player.core.youtube.YouTubeClient.userAgentForClientParam(dataSpec.uri.getQueryParameter("c"))
                ?: com.lnxv.player.core.youtube.YouTubeClient.streamUserAgent
        } else {
            null
        }
        if (ua != null) delegate.setRequestProperty("User-Agent", ua) else delegate.clearRequestProperty("User-Agent")
        // HLS manifests/segments (path-style URLs) must not be turned into bounded chunk requests.
        chunked = googlevideo && dataSpec.uri.path == "/videoplayback"
        active = true
        if (!chunked) {
            chunkEndExclusive = Long.MAX_VALUE
            totalLength = C.LENGTH_UNSET.toLong()
            return delegate.open(dataSpec)
        }
        totalLength = clenOf(dataSpec.uri)
        return openChunk()
    }

    /** @return bytes remaining for the caller (not just for this chunk). */
    private fun openChunk(): Long {
        val baseSpec = spec ?: throw IOException("googlevideo data source used before open()")
        val streamEnd = minOf(endExclusive, if (totalLength > 0) totalLength else Long.MAX_VALUE)
        if (position >= streamEnd) {
            active = false
            return 0
        }
        val chunkEnd = minOf(position + CHUNK_SIZE, streamEnd)
        val chunkSpec = baseSpec.buildUpon()
            .setPosition(position)
            .setLength(chunkEnd - position)
            .build()
        delegate.open(chunkSpec)
        chunkEndExclusive = chunkEnd
        if (totalLength <= 0) totalLength = totalLengthFromHeaders() ?: C.LENGTH_UNSET.toLong()
        return if (endExclusive == Long.MAX_VALUE) {
            if (totalLength > 0) totalLength - position else chunkEnd - position
        } else {
            endExclusive - position
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!active) return C.RESULT_END_OF_INPUT
        var reopens = 0
        while (true) {
            val read = delegate.read(buffer, offset, length)
            if (read > 0) {
                position += read
                return read
            }
            if (read != C.RESULT_END_OF_INPUT) return read
            // End of the current chunk: continue with the next one, as if it were one long stream.
            val streamEnd = minOf(endExclusive, if (totalLength > 0) totalLength else Long.MAX_VALUE)
            if (!chunked || position < chunkEndExclusive || position >= streamEnd) {
                active = false
                return C.RESULT_END_OF_INPUT
            }
            if (reopens++ >= MAX_CHUNK_REOPENS) return C.RESULT_END_OF_INPUT
            delegate.close()
            try {
                openChunk()
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                // 416 means we asked past the end: that is simply EOF.
                if (e.responseCode == 416) {
                    totalLength = position
                    active = false
                    return C.RESULT_END_OF_INPUT
                }
                throw e
            } catch (e: InterruptedIOException) {
                throw e
            }
        }
    }

    override fun close() {
        active = false
        position = 0
        chunkEndExclusive = 0
        totalLength = C.LENGTH_UNSET.toLong()
        delegate.close()
    }

    override fun addTransferListener(transferListener: TransferListener) =
        delegate.addTransferListener(transferListener)

    override fun getUri(): Uri = delegate.uri ?: spec?.uri ?: Uri.EMPTY

    override fun getResponseCode(): Int = delegate.responseCode

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun setRequestProperty(name: String, value: String) = delegate.setRequestProperty(name, value)

    override fun clearRequestProperty(name: String) = delegate.clearRequestProperty(name)

    override fun clearAllRequestProperties() = delegate.clearAllRequestProperties()

    private fun totalLengthFromHeaders(): Long? {
        val header = delegate.responseHeaders.entries
            .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull() ?: return null
        // e.g. "bytes 0-1048575/21835051"
        val slash = header.lastIndexOf('/')
        if (slash < 0) return null
        return header.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0 }
    }

    private fun clenOf(uri: Uri): Long {
        if (!isGooglevideo(uri)) return C.LENGTH_UNSET.toLong()
        return runCatching { uri.getQueryParameter("clen")?.toLongOrNull() }.getOrNull()
            ?.takeIf { it > 0 } ?: C.LENGTH_UNSET.toLong()
    }

    private fun isGooglevideo(uri: Uri): Boolean {
        val host = uri.host ?: return false
        return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
    }

    companion object {
        /** Large enough to keep request overhead low, small enough to stay inside YouTube's allowed window. */
        private const val CHUNK_SIZE = 1024L * 1024L
        private const val MAX_CHUNK_REOPENS = 512
    }
}
