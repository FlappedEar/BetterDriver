package com.flappedear.betterdriver.coach

import android.graphics.BitmapFactory
import com.flappedear.betterdriver.coach.model.OrthoFetch
import com.flappedear.betterdriver.recorder.log.DebugLog
import com.flappedear.betterdriver.timing.venue.map.OrthoTile
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Android's part of the venue map (FBBD-515): one image of the orthophoto service fetched and
 * decoded to its colours. Called on the model line's worker, never on the coach's thread. An image
 * that does not come, or comes in another size than asked for (an error page), is none.
 */
internal object OrthoImages : OrthoFetch {
    private const val Tag = "OrthoImages"
    private const val ConnectMs = 10_000
    private const val ReadMs = 30_000
    private const val Colours = 0xFFFFFF

    override fun pixels(tile: OrthoTile): IntArray? = try {
        val connection = URL(tile.url).openConnection() as HttpURLConnection
        connection.connectTimeout = ConnectMs
        connection.readTimeout = ReadMs
        try {
            colours(connection, tile)
        } finally {
            connection.disconnect()
        }
    } catch (e: IOException) {
        DebugLog.i(Tag, "image ${tile.col},${tile.row} not fetched: $e")
        null
    }

    private fun colours(connection: HttpURLConnection, tile: OrthoTile): IntArray? {
        val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
        if (bitmap == null || bitmap.width != tile.widthPx || bitmap.height != tile.heightPx) {
            DebugLog.i(Tag, "image ${tile.col},${tile.row} not usable: http ${connection.responseCode}")
            return null
        }
        val pixels = IntArray(tile.widthPx * tile.heightPx)
        bitmap.getPixels(pixels, 0, tile.widthPx, 0, 0, tile.widthPx, tile.heightPx)
        bitmap.recycle()
        for (i in pixels.indices) pixels[i] = pixels[i] and Colours
        return pixels
    }
}
