package com.lnxv.player.playback.engine

import android.util.Log
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Thin HttpDataSource wrapper that logs which host/stream rejected a request. The full signed URL is
 * deliberately not logged: it is a short-lived bearer credential, and a full URL in logcat is noise,
 * not signal.
 */
class HttpFailureLoggerFactory(private val delegate: HttpDataSource.Factory) : HttpDataSource.Factory {
    override fun createDataSource(): HttpDataSource = HttpFailureLogger(delegate.createDataSource())

    override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory {
        delegate.setDefaultRequestProperties(defaultRequestProperties)
        return this
    }
}

private class HttpFailureLogger(private val delegate: HttpDataSource) : HttpDataSource {
    override fun open(dataSpec: DataSpec): Long = try {
        delegate.open(dataSpec)
    } catch (e: HttpDataSource.HttpDataSourceException) {
        Log.e(
            "LNXVHttp",
            "HTTP failure (${e.message}) host=${dataSpec.uri.host} " +
                "itag=${dataSpec.uri.getQueryParameter("itag")} " +
                "range=${dataSpec.position}+${dataSpec.length} headers=${dataSpec.httpRequestHeaders.keys}",
            e
        )
        throw e
    }

    override fun close() = delegate.close()

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = delegate.read(buffer, offset, length)

    override fun addTransferListener(transferListener: TransferListener) = delegate.addTransferListener(transferListener)

    override fun getUri() = delegate.uri

    override fun getResponseCode(): Int = delegate.responseCode

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun setRequestProperty(name: String, value: String) = delegate.setRequestProperty(name, value)

    override fun clearRequestProperty(name: String) = delegate.clearRequestProperty(name)

    override fun clearAllRequestProperties() = delegate.clearAllRequestProperties()
}
