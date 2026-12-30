// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 the "Tableau de bord moto" contributors.
// Added in the "Tableau de bord moto" modified version of OpenCfMoto (2026-12-30).
// Free software under the GNU AGPL v3 or later; see LICENSE and NOTICE.
package dev.zanderp.opencfmoto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File

/**
 * Glues pictures drawn by the page into a short silent film (MP4, H.264), to share a ride: see FILM in
 * `assets/tdb/index.html`. The page draws a picture, hands it over and waits before drawing the next one,
 * so the phone is never more than a few pictures behind.
 *
 * The encoder gives each picture the time at which it was drawn, which means nothing here: the film
 * counts its pictures instead, one every 1/[fps] of a second.
 *
 * Not thread-safe: [TdbHome] calls it from WebView's own thread only, under a lock.
 */
internal class TdbFilm private constructor(
    private val codec: MediaCodec,
    private val surface: Surface,
    private val muxer: MediaMuxer,
    private val file: File,
    val width: Int,
    val height: Int,
    private val fps: Int,
) {
    private val info = MediaCodec.BufferInfo()
    private val whole = Rect(0, 0, width, height)
    /** Two pictures in turn: the one before may still be on its way to the encoder. */
    private val pictures = arrayOfNulls<Bitmap>(2)
    private var track = -1
    private var given = 0
    private var written = 0
    private var over = false
    private var closed = false

    /** One more picture. False if it is not one. Throws if the encoder gave up: the film is lost. */
    fun add(jpeg: ByteArray): Boolean {
        val picture = decode(jpeg) ?: return false
        val canvas = surface.lockHardwareCanvas()
        try {
            canvas.drawBitmap(picture, null, whole, null)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        given++
        drain(if (given - written > BEHIND) WAIT_US else 0L)
        return true
    }

    /** The end: writes what is left. The film, or null if there is nothing worth showing. */
    fun finish(): File? {
        codec.signalEndOfInputStream()
        val limit = System.nanoTime() + END_NS
        while (!over && System.nanoTime() < limit) drain(WAIT_US)
        val good = over && written >= fps
        close(keep = good)
        return file.takeIf { good }
    }

    /** Lets go of everything. Without [keep], the file goes too. */
    fun close(keep: Boolean = false) {
        if (closed) return
        closed = true
        for (step in listOf<() -> Unit>({ codec.stop() }, { codec.release() }, { surface.release() }, { if (track >= 0) muxer.stop() }, { muxer.release() })) {
            try { step() } catch (_: Exception) { }
        }
        if (!keep) file.delete()
    }

    private fun decode(jpeg: ByteArray): Bitmap? {
        val i = given % 2
        val options = BitmapFactory.Options()
        options.inMutable = true
        options.inBitmap = pictures[i]
        val picture = try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        } catch (_: IllegalArgumentException) { // another size: a new one
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        }
        if (picture != null) pictures[i] = picture
        return picture
    }

    /** Takes what the encoder has ready; waits [waitUs] for the first piece only. */
    private fun drain(waitUs: Long) {
        var wait = waitUs
        while (!over) {
            val i = codec.dequeueOutputBuffer(info, wait)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                check(track < 0) { "format changed twice" }
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (i >= 0) {
                val data = codec.getOutputBuffer(i)
                val setup = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 // already in the format
                if (data != null && info.size > 0 && !setup && track >= 0) {
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    info.presentationTimeUs = written * 1_000_000L / fps
                    muxer.writeSampleData(track, data, info)
                    written++
                }
                over = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                codec.releaseOutputBuffer(i, false)
            } else {
                return
            }
            wait = 0L
        }
    }

    companion object {
        /** An encoder keeps a few pictures before it gives the first one back. Beyond this, we wait for it. */
        private const val BEHIND = 6
        private const val WAIT_US = 100_000L
        private const val END_NS = 6_000_000_000L

        /** Width, height, bits per second: the size of a story first, then a smaller one. */
        private val SIZES = listOf(Triple(1080, 1920, 9_000_000), Triple(720, 1280, 5_000_000))

        /** Null when this phone cannot make a film. */
        fun start(file: File, fps: Int, log: (String) -> Unit): TdbFilm? {
            for ((w, h, rate) in SIZES) {
                try { return open(file, w, h, rate, fps) } catch (e: Exception) { log("[TDB] film ${w}x$h: $e") }
            }
            return null
        }

        private fun open(file: File, w: Int, h: Int, rate: Int, fps: Int): TdbFilm {
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            var surface: Surface? = null
            try {
                val able = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                check(able != null && able.isSizeSupported(w, h)) { "size not supported" }
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                format.setInteger(MediaFormat.KEY_BIT_RATE, rate)
                format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0) // pictures come out in the order they went in
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = codec.createInputSurface()
                codec.start()
                file.parentFile?.mkdirs()
                return TdbFilm(codec, surface, MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4), file, w, h, fps)
            } catch (e: Exception) {
                surface?.release()
                codec.release()
                throw e
            }
        }
    }
}
