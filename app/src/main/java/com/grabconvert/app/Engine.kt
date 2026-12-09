package com.grabconvert.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextPaint
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.*
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class St { QUEUED, RUNNING, DONE, ERROR }

data class WorkItem(
    val id: String, val title: String, val st: St = St.QUEUED, val progress: Float = 0f, val info: String = "",
    val uri: Uri? = null, val mime: String = "", val error: String? = null, val download: Boolean = false,
)

class Picked(val uri: Uri, val name: String, val size: Long)
data class ConvOpts(val imgQ: Int = 90, val imgW: Int = 0, val abr: Int = 320, val vq: String = "bal", val vh: Int = 0)
data class DlReq(val url: String, val audio: Boolean, val quality: String, val fmt: String, val abr: String,
                 val playlist: Boolean, val subs: Boolean)

private val IMG = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "heic", "heif")
private val AUD = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma")
private val VID = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp")
private val TXT = setOf("md", "markdown", "txt")

fun kindOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    in IMG -> "image"; in AUD -> "audio"; in VID -> "video"; in TXT -> "text"; else -> "doc"
}

fun mimeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"

object Engine {
    lateinit var app: Application
    lateinit var prefs: Prefs
    val items = MutableStateFlow<List<WorkItem>>(emptyList())
    val sharedUrl = MutableStateFlow<String?>(null)
    var ffmpegPath by mutableStateOf<File?>(null)
    var initError by mutableStateOf<String?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ready = CompletableDeferred<Boolean>()
    private val gate = Semaphore(2)
    private val handles = mutableMapOf<String, Job>()
    private val procs = mutableMapOf<String, Process>()
    private var active = 0

    fun init(a: Application) {
        app = a
        prefs = Prefs(a)
        val nm = a.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("work", "Background work", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("done", "Finished jobs", NotificationManager.IMPORTANCE_DEFAULT))
        scope.launch {
            try {
                YoutubeDL.getInstance().init(a)
                FFmpeg.getInstance().init(a)
                ready.complete(true)
            } catch (e: Exception) {
                initError = e.message ?: "unknown error"
                ready.complete(false)
            }
            // Extra formats (MP3, FLAC, WebM...) use the FFmpeg binary that ships with the download engine, if present.
            ffmpegPath = File(a.applicationInfo.nativeLibraryDir).listFiles()
                ?.firstOrNull { it.name.startsWith("libffmpeg") && !it.name.contains("zip") && it.canExecute() }
        }
    }

    fun targetsFor(k: String): List<String> {
        val extra = ffmpegPath != null
        return when (k) {
            "image" -> listOf("png", "jpg", "webp", "pdf")
            "text" -> listOf("pdf")
            "audio" -> listOf("m4a") + if (extra) listOf("mp3", "flac", "wav", "ogg", "opus") else emptyList()
            "video" -> listOf("mp4", "m4a") + if (extra) listOf("mp3", "mkv", "webm", "gif", "wav") else emptyList()
            else -> emptyList()
        }
    }

    // ---------- bookkeeping ----------
    private fun add(title: String, dl: Boolean): String {
        val id = System.nanoTime().toString(36)
        items.update { listOf(WorkItem(id, title, download = dl)) + it }
        return id
    }

    private fun upd(id: String, f: (WorkItem) -> WorkItem) = items.update { l -> l.map { if (it.id == id) f(it) else it } }

    fun cancel(id: String) {
        handles[id]?.cancel()
        procs[id]?.destroy()
        try { YoutubeDL.getInstance().destroyProcessById(id) } catch (e: Exception) { }
    }

    fun remove(id: String) { cancel(id); items.update { l -> l.filter { it.id != id } } }
    fun clearFinished() = items.update { l -> l.filter { it.st == St.RUNNING || it.st == St.QUEUED } }

    private fun begin() {
        synchronized(this) {
            active++
            if (active == 1) {
                try { app.startForegroundService(Intent(app, KeepAliveService::class.java)) } catch (e: Exception) { }
            }
        }
    }

    private fun end() {
        synchronized(this) {
            active--
            if (active == 0) app.stopService(Intent(app, KeepAliveService::class.java))
        }
    }

    private fun launchJob(id: String, block: suspend () -> Unit) {
        val j = scope.launch {
            gate.withPermit {
                begin()
                upd(id) { it.copy(st = St.RUNNING) }
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    upd(id) { it.copy(st = St.ERROR, error = (e.message ?: "Failed").take(200)) }
                    notifyDone(id, false)
                } finally { end() }
            }
        }
        handles[id] = j
        j.invokeOnCompletion { cause ->
            if (cause is CancellationException) upd(id) { if (it.st == St.DONE) it else it.copy(st = St.ERROR, error = "Cancelled") }
            handles.remove(id)
        }
    }

    private fun done(id: String, uri: Uri, name: String, title: String? = null) {
        upd(id) { it.copy(st = St.DONE, progress = 1f, info = "", uri = uri, mime = mimeOf(name), title = title ?: it.title) }
        notifyDone(id, true)
    }

    private fun notifyDone(id: String, ok: Boolean) {
        if (!prefs.b("notify", true)) return
        val w = items.value.firstOrNull { it.id == id } ?: return
        try {
            val b = Notification.Builder(app, "done").setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(if (ok) "Finished" else "Failed").setContentText(w.title).setAutoCancel(true)
            if (ok && w.uri != null) {
                val open = Intent(Intent.ACTION_VIEW).setDataAndType(w.uri, w.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                b.setContentIntent(PendingIntent.getActivity(app, 0, open, PendingIntent.FLAG_IMMUTABLE))
            }
            app.getSystemService(NotificationManager::class.java).notify(id.hashCode(), b.build())
        } catch (e: Exception) { }
    }

    // ---------- files ----------
    private fun save(f: File, name: String): Uri {
        val folder = prefs.s("folder", "GrabConvert").replace(Regex("[\\\\/:*?\"<>|]"), "").trim().ifEmpty { "GrabConvert" }
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/$folder")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val r = app.contentResolver
        val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("Couldn't create the file in Downloads.")
        r.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        r.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun copyIn(id: String, p: Picked): File {
        val f = File(app.cacheDir, "in_${id}_" + p.name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        app.contentResolver.openInputStream(p.uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    // ---------- convert ----------
    fun convert(p: Picked, target: String, o: ConvOpts) {
        val id = add(p.name, false)
        launchJob(id) {
            val src = copyIn(id, p)
            val out = File(app.cacheDir, "out_$id.$target")
            try {
                val k = kindOf(p.name)
                when {
                    k == "text" && target == "pdf" ->
                        textToPdf(src.readText(), p.name.substringAfterLast('.').lowercase() != "txt", out)
                    k == "image" -> imageConvert(src, target, o, out)
                    else -> avConvert(id, src, k, target, o, out)
                }
                val name = p.name.substringBeforeLast('.') + "." + target
                done(id, save(out, name), name)
            } finally { src.delete(); out.delete() }
        }
    }

    private fun imageConvert(src: File, target: String, o: ConvOpts, out: File) {
        var bmp = BitmapFactory.decodeFile(src.absolutePath) ?: error("Can't read this image.")
        if (o.imgW > 0 && bmp.width > o.imgW) {
            bmp = Bitmap.createScaledBitmap(bmp, o.imgW, (bmp.height * o.imgW.toFloat() / bmp.width).toInt().coerceAtLeast(1), true)
        }
        if (target == "pdf") {
            val d = PdfDocument()
            val pg = d.startPage(PdfDocument.PageInfo.Builder(bmp.width, bmp.height, 1).create())
            pg.canvas.drawBitmap(bmp, 0f, 0f, null)
            d.finishPage(pg)
            out.outputStream().use { d.writeTo(it) }
            d.close()
            return
        }
        if (target == "jpg") {  // JPEG has no transparency: put the picture on white
            val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
            bmp = flat
        }
        val fmt = when (target) {
            "jpg" -> Bitmap.CompressFormat.JPEG
            "png" -> Bitmap.CompressFormat.PNG
            else -> webp()
        }
        out.outputStream().use { bmp.compress(fmt, o.imgQ, it) }
    }

    @Suppress("DEPRECATION")
    private fun webp(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    private suspend fun avConvert(id: String, src: File, k: String, target: String, o: ConvOpts, out: File) {
        val vBit = when (o.vq) { "high" -> 8_000_000; "bal" -> 4_000_000; else -> 1_500_000 }
        when {
            target == "mp4" && k == "video" -> transform(id, src, out, false, null, null, o.vh, vBit, o.abr * 1000)
            target == "m4a" && (k == "audio" || k == "video") -> transform(id, src, out, true, null, null, 0, vBit, o.abr * 1000)
            else -> ffmpeg(id, src, target, o, out)
        }
    }

    // Hardware-accelerated path (Android's own Media3 Transformer): MP4 video and M4A audio.
    private suspend fun transform(id: String, src: File, out: File, audioOnly: Boolean, startMs: Long?, endMs: Long?,
                                  height: Int, vBit: Int, aBit: Int) {
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Unit> { cont ->
                val mib = MediaItem.Builder().setUri(Uri.fromFile(src))
                if (startMs != null || endMs != null) {
                    val c = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs ?: 0L)
                    if (endMs != null) c.setEndPositionMs(endMs)
                    mib.setClippingConfiguration(c.build())
                }
                val fx: List<Effect> = if (height > 0) listOf(Presentation.createForHeight(height)) else emptyList()
                val edited = EditedMediaItem.Builder(mib.build()).setRemoveVideo(audioOnly)
                    .setEffects(Effects(emptyList(), fx)).build()
                val enc = DefaultEncoderFactory.Builder(app)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(vBit).build())
                    .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(aBit).build())
                    .build()
                val tr = Transformer.Builder(app)
                    .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(enc)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(Unit)
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (cont.isActive) cont.resumeWithException(Exception("This file couldn't be converted (error ${exportException.errorCode})."))
                        }
                    }).build()
                tr.start(edited, out.absolutePath)
                val h = Handler(Looper.getMainLooper())
                val ph = ProgressHolder()
                val tick = object : Runnable {
                    override fun run() {
                        if (!cont.isActive) return
                        if (tr.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            upd(id) { it.copy(progress = (ph.progress / 100f).coerceIn(0f, 0.99f)) }
                        }
                        h.postDelayed(this, 500)
                    }
                }
                h.post(tick)
                cont.invokeOnCancellation { h.post { tr.cancel() } }
            }
        }
    }

    // FFmpeg path: MP3, FLAC, WAV, OGG, Opus, MKV, WebM, GIF.
    private suspend fun ffmpeg(id: String, src: File, target: String, o: ConvOpts, out: File) {
        val bin = ffmpegPath ?: error("This format needs FFmpeg, which isn't available in this build.")
        val vf = if (o.vh > 0) listOf("-vf", "scale=-2:${o.vh}") else emptyList()
        val crf = when (o.vq) { "high" -> 18; "bal" -> 23; else -> 28 }
        val tries: List<List<String>> = when (target) {
            "mp3", "ogg", "opus" -> listOf(listOf("-vn", "-b:a", "${o.abr}k"))
            "flac", "wav" -> listOf(listOf("-vn"))
            "gif" -> listOf(listOf("-vf", "fps=12,scale=480:-1:flags=lanczos"))
            "mkv", "mov", "mp4" -> listOf(
                listOf("-c:v", "libx264", "-crf", "$crf", "-c:a", "aac", "-b:a", "192k") + vf,
                listOf("-c:v", "mpeg4", "-q:v", "4", "-c:a", "aac", "-b:a", "192k") + vf)
            "webm" -> listOf(listOf("-c:v", "libvpx-vp9", "-crf", "${crf + 7}", "-b:v", "0", "-c:a", "libopus") + vf)
            else -> listOf(emptyList())
        }
        var last = "FFmpeg failed."
        for (a in tries) { last = runFfmpeg(id, bin, src, a, out) ?: return }
        error(last)
    }

    private suspend fun runFfmpeg(id: String, bin: File, src: File, args: List<String>, out: File): String? =
        withContext(Dispatchers.IO) {
            val dur = durationSec(src)
            val cmd = listOf(bin.absolutePath, "-y", "-loglevel", "error", "-progress", "pipe:1", "-nostats",
                "-i", src.absolutePath) + args + out.absolutePath
            val pb = ProcessBuilder(cmd)
            pb.environment()["LD_LIBRARY_PATH"] = app.applicationInfo.nativeLibraryDir
            val p = pb.start()
            procs[id] = p
            val err = StringBuilder()
            Thread { p.errorStream.bufferedReader().forEachLine { err.appendLine(it) } }.start()
            try {
                p.inputStream.bufferedReader().forEachLine { l ->
                    if (dur > 0 && (l.startsWith("out_time_us=") || l.startsWith("out_time_ms="))) {
                        l.substringAfter('=').toLongOrNull()?.let { us ->
                            upd(id) { it.copy(progress = (us / 1e6 / dur).toFloat().coerceIn(0f, 0.99f)) }
                        }
                    }
                }
                if (p.waitFor() == 0) null else err.toString().trim().lines().lastOrNull().orEmpty().ifEmpty { "FFmpeg failed." }
            } finally { procs.remove(id); p.destroy() }
        }

    private fun durationSec(f: File): Double = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(f.absolutePath)
        val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull() ?: 0.0
        r.release()
        d / 1000
    } catch (e: Exception) { 0.0 }

    // ---------- tools ----------
    fun trim(p: Picked, startMs: Long, endMs: Long?) {
        val id = add(p.name, false)
        launchJob(id) {
            val src = copyIn(id, p)
            val audio = kindOf(p.name) == "audio"
            val ext = if (audio) "m4a" else "mp4"
            val out = File(app.cacheDir, "out_$id.$ext")
            try {
                transform(id, src, out, audio, startMs, endMs, 0, 8_000_000, 192_000)
                val name = p.name.substringBeforeLast('.') + "_trimmed." + ext
                done(id, save(out, name), name)
            } finally { src.delete(); out.delete() }
        }
    }

    fun shrink(p: Picked, height: Int, vq: String) {
        val id = add(p.name, false)
        launchJob(id) {
            val src = copyIn(id, p)
            val out = File(app.cacheDir, "out_$id.mp4")
            try {
                val vBit = when (vq) { "high" -> 8_000_000; "bal" -> 4_000_000; else -> 1_500_000 }
                transform(id, src, out, false, null, null, height, vBit, 192_000)
                val name = p.name.substringBeforeLast('.') + "_small.mp4"
                done(id, save(out, name), name)
            } finally { src.delete(); out.delete() }
        }
    }

    // ---------- download ----------
    private val ansi = Regex("\u001B\\[[0-9;]*m")
    private val speed = Regex("at\\s+([\\d.]+\\s*[KMG]?i?B/s)")

    fun download(r: DlReq) {
        val id = add(r.url, true)
        launchJob(id) {
            if (!ready.await()) error("The download engine couldn't start: ${initError ?: "unknown error"}")
            val dir = File(app.cacheDir, "dl_$id").apply { mkdirs() }
            try {
                val q = YoutubeDLRequest(r.url)
                q.addOption("-o", "${dir.absolutePath}/%(title).120B.%(ext)s")
                q.addOption("--no-mtime")
                q.addOption("--no-colors")
                if (!r.playlist) q.addOption("--no-playlist")
                if (r.audio) {
                    q.addOption("-x")
                    q.addOption("--audio-format", r.fmt)
                    if (r.fmt in setOf("mp3", "m4a", "opus")) q.addOption("--audio-quality", "${r.abr}K")
                } else {
                    val h = if (r.quality == "best") "" else "[height<=${r.quality}]"
                    q.addOption("-f", "bv*$h+ba/b$h")
                    q.addOption("--merge-output-format", r.fmt)
                    if (r.subs && r.fmt != "webm") {
                        q.addOption("--write-subs"); q.addOption("--sub-langs", "en.*,he,ja"); q.addOption("--embed-subs")
                    }
                }
                val cb: (Float, Long, String) -> Unit = { p, eta, line ->
                    val s = speed.find(ansi.replace(line, ""))?.groupValues?.get(1).orEmpty()
                    val e = if (eta > 0) "${eta / 60}:${"%02d".format(eta % 60)} left" else ""
                    val info = if (p >= 99.9f) "Finishing up…" else listOf(s, e).filter { it.isNotEmpty() }.joinToString(" · ")
                    upd(id) { it.copy(progress = (p / 100f).coerceIn(0f, 0.95f), info = info) }
                }
                YoutubeDL.getInstance().execute(q, id, cb)
                val files = dir.listFiles()?.filter { it.isFile && it.extension.lowercase() !in setOf("part", "ytdl", "vtt", "srt", "json", "temp") }
                    .orEmpty().sortedBy { it.name }
                if (files.isEmpty()) error("Nothing was downloaded.")
                var uri: Uri? = null
                for (f in files) uri = save(f, f.name)
                done(id, uri!!, files.last().name, if (files.size == 1) files[0].name else "${files.size} files")
            } finally { dir.deleteRecursively() }
        }
    }

    /** Fixes downloads when a site changes. Returns a short message. */
    suspend fun updateEngine(): String = withContext(Dispatchers.IO) {
        try {
            ready.await()
            val s = YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
            if (s.toString().contains("ALREADY", true)) "Already up to date." else "Updated."
        } catch (e: Exception) { "Couldn't update: ${e.message ?: "check your connection"}" }
    }
}

/** Plain text and Markdown to PDF. Headings and bullets are styled; everything else is wrapped text. */
fun textToPdf(text: String, markdown: Boolean, out: File) {
    val w = 595; val h = 842; val m = 48f
    val doc = PdfDocument()
    var n = 1
    var page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, n).create())
    var c = page.canvas
    var y = m
    val paint = TextPaint().apply { isAntiAlias = true; color = Color.BLACK }
    fun newPage() {
        doc.finishPage(page); n++
        page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, n).create()); c = page.canvas; y = m
    }
    for (raw in text.lines()) {
        var line = raw; var size = 11f; var bold = false
        if (markdown) {
            val hd = Regex("^(#{1,6})\\s+(.*)").find(line)
            if (hd != null) {
                size = when (hd.groupValues[1].length) { 1 -> 22f; 2 -> 18f; 3 -> 15f; else -> 13f }
                bold = true; line = hd.groupValues[2]
            } else line = line.replace(Regex("^\\s*[-*]\\s+"), "• ")
            line = line.replace("**", "").replace("`", "")
        }
        paint.textSize = size; paint.isFakeBoldText = bold
        val lh = size * 1.4f
        if (line.isBlank()) { y += lh * 0.6f; if (y > h - m) newPage(); continue }
        var s = line
        while (s.isNotEmpty()) {
            val fit = paint.breakText(s, true, w - 2 * m, null).coerceAtLeast(1)
            var take = fit
            if (fit < s.length) { val sp = s.lastIndexOf(' ', fit - 1); if (sp > 0) take = sp + 1 }
            if (y + lh > h - m) newPage()
            c.drawText(s.substring(0, take).trimEnd(), m, y + size, paint)
            y += lh
            s = s.substring(take)
        }
    }
    doc.finishPage(page)
    out.outputStream().use { doc.writeTo(it) }
    doc.close()
}
