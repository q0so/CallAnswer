package com.autoanswer.recorder

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One saved recording, wherever it lives (Downloads, a custom folder, or the app's private folder). */
data class Rec(
    val key: String,
    val name: String,
    val uri: Uri,
    val size: Long,
    val modified: Long,
    val file: File?,
) {
    val seconds: Long get() = ((size - 44) / 32000).coerceAtLeast(0)
}

object Recordings {
    var version by mutableIntStateOf(0)

    /** Working folder (raw PCM while a call runs) and fallback home of recordings that could not be published. */
    fun dir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "recordings").apply { mkdirs() }

    fun bump() {
        Handler(Looper.getMainLooper()).post { version++ }
    }

    // ------------------------------------------------------------------ destination

    private fun folder(): String {
        val f = Prefs.downloadsFolder.trim().trim('/').replace(Regex("[\\\\:*?\"<>|]"), "_")
        return f.ifEmpty { "CallAnswer" }
    }

    fun treeLabel(): String? = Prefs.treeUri?.let { runCatching { Uri.parse(it).lastPathSegment }.getOrNull() }

    fun describeDestination(): String =
        if (Prefs.storageMode == "tree" && Prefs.treeUri != null) "Custom folder: ${treeLabel() ?: "selected"}"
        else "Downloads/${folder()}"

    // ------------------------------------------------------------------ listing

    fun list(ctx: Context): List<Rec> {
        val out = ArrayList<Rec>()
        dir(ctx).listFiles { f -> f.extension == "wav" }?.forEach {
            out.add(Rec("file:${it.absolutePath}", it.name, Uri.fromFile(it), it.length(), it.lastModified(), it))
        }
        out.addAll(listDownloads(ctx))
        if (Prefs.treeUri != null) out.addAll(listTree(ctx))
        return out.sortedByDescending { it.modified }
    }

    private fun listDownloads(ctx: Context): List<Rec> {
        val out = ArrayList<Rec>()
        try {
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
            )
            val sel = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("${Environment.DIRECTORY_DOWNLOADS}/${folder()}/%", "%.wav")
            ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))
                    out.add(Rec(uri.toString(), c.getString(1) ?: "recording.wav", uri, c.getLong(2), c.getLong(3) * 1000, null))
                }
            }
        } catch (_: Throwable) { /* nothing visible */ }
        return out
    }

    private fun listTree(ctx: Context): List<Rec> {
        val out = ArrayList<Rec>()
        val s = Prefs.treeUri ?: return out
        try {
            val tree = Uri.parse(s)
            val root = DocumentsContract.getTreeDocumentId(tree)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            ctx.contentResolver.query(children, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (!name.endsWith(".wav", ignoreCase = true)) continue
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    out.add(Rec(uri.toString(), name, uri, c.getLong(2), c.getLong(3), null))
                }
            }
        } catch (_: Throwable) { /* folder gone or permission lost */ }
        return out
    }

    // ------------------------------------------------------------------ saving / deleting

    /** Copies a finished WAV from the working folder to the chosen destination. Returns a log line. */
    fun publish(ctx: Context, wav: File): String {
        return try {
            if (Prefs.storageMode == "tree" && Prefs.treeUri != null) publishTree(ctx, wav) else publishDownloads(ctx, wav)
            wav.delete()
            "Saved ${wav.name} to ${describeDestination()}"
        } catch (t: Throwable) {
            "Could not copy ${wav.name} to ${describeDestination()} (${t.message}); it stays in the app folder"
        }
    }

    private fun publishDownloads(ctx: Context, wav: File) {
        val cr = ctx.contentResolver
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, wav.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${folder()}")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: error("MediaStore insert failed")
        try {
            val os = cr.openOutputStream(uri) ?: error("cannot open output stream")
            os.use { out -> wav.inputStream().use { it.copyTo(out) } }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            cr.update(uri, done, null, null)
        } catch (t: Throwable) {
            runCatching { cr.delete(uri, null, null) }
            throw t
        }
    }

    private fun publishTree(ctx: Context, wav: File) {
        val cr = ctx.contentResolver
        val tree = Uri.parse(Prefs.treeUri!!)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(cr, parent, "audio/wav", wav.name) ?: error("createDocument failed")
        try {
            val os = cr.openOutputStream(doc) ?: error("cannot open output stream")
            os.use { out -> wav.inputStream().use { it.copyTo(out) } }
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, doc) }
            throw t
        }
    }

    fun delete(ctx: Context, r: Rec) {
        try {
            val f = r.file
            if (f != null) f.delete()
            else if (DocumentsContract.isDocumentUri(ctx, r.uri)) DocumentsContract.deleteDocument(ctx.contentResolver, r.uri)
            else ctx.contentResolver.delete(r.uri, null, null)
        } catch (t: Throwable) {
            SessionLog.add("Delete failed: ${t.message}")
        }
    }
}

object WavWriter {
    /** Raw 16-bit mono little-endian PCM -> WAV. */
    fun pcmToWav(pcm: File, wav: File, rate: Int) {
        val len = pcm.length().toInt()
        FileOutputStream(wav).use { out ->
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + len)
            h.put("WAVE".toByteArray()); h.put("fmt ".toByteArray())
            h.putInt(16); h.putShort(1.toShort()); h.putShort(1.toShort())
            h.putInt(rate); h.putInt(rate * 2)
            h.putShort(2.toShort()); h.putShort(16.toShort())
            h.put("data".toByteArray()); h.putInt(len)
            out.write(h.array())
            pcm.inputStream().use { it.copyTo(out) }
        }
    }
}

/** In-app playback of saved recordings (never used during a call), with seek and 1x / 1.5x / 2x speed. */
object RecordingPlayer {
    var current by mutableStateOf<Rec?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var positionMs by mutableIntStateOf(0)
        private set
    var durationMs by mutableIntStateOf(0)
        private set
    var speed by mutableFloatStateOf(1f)
        private set

    private var mp: MediaPlayer? = null
    private val h = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val p = mp ?: return
            try { if (p.isPlaying) positionMs = p.currentPosition } catch (_: Throwable) {}
            h.postDelayed(this, 120)
        }
    }

    fun play(ctx: Context, r: Rec) {
        if (current?.key == r.key && mp != null) { toggle(); return }
        close()
        try {
            val p = MediaPlayer()
            p.setDataSource(ctx.applicationContext, r.uri)
            p.setOnCompletionListener {
                isPlaying = false
                positionMs = durationMs
            }
            p.prepare()
            mp = p
            current = r
            durationMs = p.duration
            positionMs = 0
            p.start()
            isPlaying = true
            applySpeed()
            h.removeCallbacks(ticker)
            h.post(ticker)
        } catch (t: Throwable) {
            SessionLog.add("Playback failed: ${t.message}")
            close()
        }
    }

    fun toggle() {
        val p = mp ?: return
        try {
            if (p.isPlaying) {
                p.pause()
                isPlaying = false
            } else {
                if (positionMs >= durationMs - 50) { p.seekTo(0); positionMs = 0 }
                p.start()
                isPlaying = true
                applySpeed()
            }
        } catch (_: Throwable) {}
    }

    fun seek(ms: Int) {
        try { mp?.seekTo(ms) } catch (_: Throwable) {}
        positionMs = ms
    }

    fun setSpeed(s: Float) {
        speed = s
        applySpeed()
    }

    /** MediaPlayer starts playing when playbackParams are set while paused, so pause again in that case. */
    private fun applySpeed() {
        val p = mp ?: return
        try {
            val was = p.isPlaying
            p.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
            if (!was) p.pause()
        } catch (_: Throwable) {}
    }

    fun close() {
        h.removeCallbacks(ticker)
        runCatching { mp?.release() }
        mp = null
        current = null
        isPlaying = false
        positionMs = 0
        durationMs = 0
    }
}
