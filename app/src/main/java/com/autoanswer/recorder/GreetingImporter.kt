package com.autoanswer.recorder

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteOrder

/** Decodes any audio file (MP3 etc.) to 16 kHz mono 16-bit PCM, ready for uplink injection. */
object GreetingImporter {
    private const val TARGET_RATE = 16000
    private const val MAX_SECONDS = 120

    data class Result(val name: String, val seconds: Int)

    fun import(ctx: Context, uri: Uri, out: File): Result {
        val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && i >= 0) c.getString(i) else null
        } ?: "greeting"

        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        var track = -1
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { track = i; break }
        }
        require(track >= 0) { "No audio track in file" }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()

        val raw = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        while (!outDone) {
            if (!inDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            when {
                o >= 0 -> {
                    val ob = codec.getOutputBuffer(o)!!
                    ob.position(info.offset); ob.limit(info.offset + info.size)
                    val chunk = ByteArray(info.size)
                    ob.get(chunk)
                    raw.write(chunk)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                }
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val nf = codec.outputFormat
                    rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
            if (raw.size() > rate * channels * 2 * MAX_SECONDS) break
        }
        codec.stop(); codec.release(); ex.release()

        // PCM16 -> mono
        val bytes = raw.toByteArray()
        val sb = java.nio.ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer()
        val total = sb.remaining()
        val frames = total / channels
        val mono = ShortArray(frames)
        for (f in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) sum += sb.get(f * channels + c).toInt()
            mono[f] = (sum / channels).toShort()
        }

        // resample (box average when downsampling, linear when upsampling)
        val ratio = rate.toDouble() / TARGET_RATE
        val outLen = (frames / ratio).toInt()
        val res = ByteArray(outLen * 2)
        for (i in 0 until outLen) {
            val v: Int = if (ratio > 1.0) {
                val s = (i * ratio).toInt()
                val e = minOf(((i + 1) * ratio).toInt().coerceAtLeast(s + 1), frames)
                var acc = 0L
                for (k in s until e) acc += mono[k]
                (acc / (e - s)).toInt()
            } else {
                val p = i * ratio
                val i0 = p.toInt().coerceAtMost(frames - 1)
                val i1 = minOf(i0 + 1, frames - 1)
                val fr = p - i0
                (mono[i0] * (1 - fr) + mono[i1] * fr).toInt()
            }
            res[2 * i] = (v and 0xFF).toByte()
            res[2 * i + 1] = (v shr 8).toByte()
        }
        out.writeBytes(res)
        return Result(name, outLen / TARGET_RATE)
    }
}
