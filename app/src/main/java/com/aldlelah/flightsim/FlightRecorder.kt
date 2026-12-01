package com.aldlelah.flightsim

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File

/**
 * Records a time-lapse MP4 of periodic map-view snapshots taken during an autopilot flight.
 * Frames are fed straight into a hardware video encoder through its input [Surface] and muxed
 * to a temporary file as they arrive, so memory use stays flat no matter how long the flight
 * runs — nothing keeps a growing list of bitmaps around.
 *
 * [outputFps] is the PLAYBACK frame rate of the saved video, deliberately higher than the real
 * capture rate (see [addFrame] callers, which call roughly every 400ms) — that difference is
 * what makes the saved video a sped-up "time-lapse" of a flight that may have taken minutes.
 */
class FlightRecorder(
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val outputFps: Int = 20
) {
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var inputSurface: Surface? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private var frameCount = 0L
    private val bufferInfo = MediaCodec.BufferInfo()

    var tempFile: File? = null
        private set

    /** Sets up the encoder/muxer pair. Returns false (and cleans up after itself) if this
     *  device/resolution combination can't be encoded, so the caller can just skip recording
     *  for this flight instead of crashing it. */
    fun start(cacheDir: File): Boolean {
        return try {
            val file = File(cacheDir, "flight_${System.currentTimeMillis()}.mp4")
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outputWidth, outputHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, outputFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()

            encoder = codec
            inputSurface = surface
            muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            tempFile = file
            true
        } catch (_: Exception) {
            release()
            false
        }
    }

    /** Draws one captured bitmap onto the encoder's input surface as the next frame (scaled to
     *  fill [outputWidth]x[outputHeight] regardless of the source bitmap's own size), and drains
     *  any output the encoder already has ready into the muxer. */
    fun addFrame(bitmap: Bitmap) {
        val surface = inputSurface ?: return
        try {
            val canvas = surface.lockCanvas(null)
            val src = Rect(0, 0, bitmap.width, bitmap.height)
            val dst = Rect(0, 0, outputWidth, outputHeight)
            canvas.drawBitmap(bitmap, src, dst, null)
            surface.unlockCanvasAndPost(canvas)
            frameCount++
            drainEncoder(false)
        } catch (_: Exception) {
            // Skip this one frame rather than let a transient surface error end the flight.
        }
    }

    /** Signals end-of-stream, drains every remaining encoded frame into the muxer, and closes
     *  everything down. Returns true if there was at least one real frame worth keeping. */
    fun finish(): Boolean {
        val hadFrames = frameCount > 0
        try {
            if (hadFrames) drainEncoder(true)
        } catch (_: Exception) {
        }
        release()
        return hadFrames
    }

    /** Tears everything down and deletes the temp file without finishing it properly — for when
     *  the user cancels instead of saving. */
    fun discard() {
        release()
        tempFile?.delete()
        tempFile = null
    }

    private fun drainEncoder(endOfStream: Boolean) {
        val codec = encoder ?: return
        val mux = muxer ?: return
        if (endOfStream) {
            try {
                codec.signalEndOfInputStream()
            } catch (_: Exception) {
                return
            }
        }
        while (true) {
            val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (endOfStream) continue else return
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                trackIndex = mux.addTrack(codec.outputFormat)
                mux.start()
                muxerStarted = true
            } else if (outIndex >= 0) {
                val encodedData = codec.getOutputBuffer(outIndex)
                if (encodedData != null && bufferInfo.size > 0 && muxerStarted) {
                    encodedData.position(bufferInfo.offset)
                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                    mux.writeSampleData(trackIndex, encodedData, bufferInfo)
                }
                codec.releaseOutputBuffer(outIndex, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
            }
        }
    }

    private fun release() {
        try { encoder?.stop() } catch (_: Exception) {}
        try { encoder?.release() } catch (_: Exception) {}
        try { if (muxerStarted) muxer?.stop() } catch (_: Exception) {}
        try { muxer?.release() } catch (_: Exception) {}
        try { inputSurface?.release() } catch (_: Exception) {}
        encoder = null
        muxer = null
        inputSurface = null
        muxerStarted = false
    }
}
