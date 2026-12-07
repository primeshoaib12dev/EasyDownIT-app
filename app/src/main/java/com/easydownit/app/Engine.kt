package com.easydownit.app

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Phone ke andar yt-dlp + ffmpeg chalane wala engine.
 * Logic wahi hai jo website ke Flask server (app.py) mein tha.
 */
object Engine {

    private const val MAX_MB = 2000
    private const val JOB_TTL = 30 * 60 * 1000L
    private const val INFO_TTL = 15 * 60 * 1000L

    lateinit var appContext: Context
        private set

    val jobs = ConcurrentHashMap<String, Job>()
    private val infoCache = ConcurrentHashMap<String, Cached>()

    class Opt(
        val id: String,
        val kind: String,
        val label: String,
        val badge: String,
        val size: Long?,
        val approx: Boolean,
        val sel: String,
        val mp3: Boolean = false
    ) {
        val needsMerge: Boolean get() = mp3 || sel.contains("+")
    }

    class Cached(val t: Long, val meta: JSONObject, val opts: List<Opt>)

    class Job(val id: String, val dir: File) {
        @Volatile var t: Long = System.currentTimeMillis()
        @Volatile var stage: String = "starting"
        @Volatile var percent: Double = 0.0
        @Volatile var done: Long = 0L
        @Volatile var total: Long = 0L
        @Volatile var speed: Double? = null
        @Volatile var eta: Long? = null
        @Volatile var expected: Long? = null
        @Volatile var cancel: Boolean = false
        @Volatile var finished: Boolean = false
        @Volatile var error: String? = null
        @Volatile var path: File? = null
        @Volatile var name: String? = null
        @Volatile var size: Long? = null
    }

    // ---------------------------------------------------------------- init

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        YoutubeDL.getInstance().init(appContext)
        FFmpeg.getInstance().init(appContext)
        File(appContext.cacheDir, "dl").deleteRecursively()
    }

    fun updateYtdlp(): String {
        return try {
            val st = YoutubeDL.getInstance().updateYoutubeDL(appContext, YoutubeDL.UpdateChannel.STABLE)
            infoCache.clear()
            when (st?.toString()) {
                "DONE" -> "yt-dlp update ho gaya ✔"
                "ALREADY_UP_TO_DATE" -> "yt-dlp pehle se latest hai ✔"
                else -> "yt-dlp update: $st"
            }
        } catch (e: Exception) {
            "Update fail: " + cleanErr(e)
        }
    }

    // ---------------------------------------------------------------- errors

    fun cleanErr(e: Throwable): String {
        val msg = (e.message ?: e.toString()).replace(Regex("\u001B\\[[0-9;]*m"), "").trim()
        val low = msg.lowercase()
        return when {
            "sign in to confirm" in low || "not a bot" in low ->
                "YouTube ne bot-check maanga. Thodi der baad try karo, ya Update yt-dlp dabao."
            "requested format is not available" in low ->
                "Ye quality is video ke liye available nahi. Dusri quality chuno."
            "unable to resolve host" in low || "network is unreachable" in low || "failed to resolve" in low ->
                "Internet nahi hai ya slow hai."
            "403" in low && "forbidden" in low ->
                "Site ne download block kiya (403). Update yt-dlp dabake dobara try karo."
            "private" in low || "login" in low || "log in" in low ->
                "Video private hai ya login chahiye."
            "unsupported url" in low -> "Ye link supported nahi hai."
            else -> {
                var last = msg.lines().lastOrNull { it.isNotBlank() } ?: "Unknown error"
                last = last.replace(Regex("^ERROR:\\s*"), "")
                last = last.replace(Regex("^\\[[^\\]]+\\]\\s*[\\w-]*:?\\s*"), "")
                last.take(220)
            }
        }
    }

    private fun safeName(name: String?): String {
        val n = (name ?: "video").replace(Regex("[^\\p{L}\\p{N}_\\s.-]"), "").trim()
        return n.take(80).ifEmpty { "video" }
    }

    // ---------------------------------------------------------------- JSON helpers

    private fun JSONObject.s(k: String): String? = if (isNull(k)) null else optString(k)

    private fun JSONObject.d(k: String): Double? {
        if (isNull(k)) return null
        val v = optDouble(k)
        return if (v.isNaN()) null else v
    }

    private fun JSONObject.l(k: String): Long? = d(k)?.toLong()

    // ---------------------------------------------------------------- qualities

    private fun sizeOf(f: JSONObject, dur: Double?): Long? {
        f.l("filesize")?.let { if (it > 0) return it }
        f.l("filesize_approx")?.let { if (it > 0) return it }
        val tbr = f.d("tbr")
        if (tbr != null && dur != null) return (tbr * 1000 / 8 * dur).toLong()
        return null
    }

    private fun badgeFor(short: Int): String = when {
        short >= 4320 -> "8K"
        short >= 2160 -> "4K"
        short >= 1440 -> "2K"
        short >= 1080 -> "FHD"
        short >= 720 -> "HD"
        else -> ""
    }

    private fun buildOptions(data: JSONObject): List<Opt> {
        val arr = data.optJSONArray("formats") ?: JSONArray()
        val dur = data.d("duration")
        val formats = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

        fun h(f: JSONObject): Int = f.l("height")?.toInt() ?: 0
        fun videoLike(f: JSONObject) = (f.s("vcodec") ?: "") != "none" && h(f) > 0

        val videoOnly = formats.filter { videoLike(it) && it.s("acodec") == "none" }
        val prog = formats.filter { videoLike(it) && it.s("acodec") != "none" }
        val audioOnly = formats.filter {
            it.s("vcodec") == "none" && it.s("acodec") != null && it.s("acodec") != "none"
        }

        val bestA = audioOnly.maxByOrNull {
            (if (it.s("ext") == "m4a") 1_000_000.0 else 0.0) + (it.d("abr") ?: it.d("tbr") ?: 0.0)
        }
        val aSize = bestA?.let { sizeOf(it, dur) }

        val opts = ArrayList<Opt>()
        val heights = (videoOnly + prog).map { h(it) }.distinct().sorted()
        for (hh in heights) {
            val pv = videoOnly.filter { h(it) == hh }.maxByOrNull { it.d("tbr") ?: 0.0 }
            val pp = prog.filter { h(it) == hh }.maxByOrNull { it.d("tbr") ?: 0.0 }
            val ref = pv ?: pp ?: continue
            val w = ref.l("width")?.toInt()
            val short = if (w != null && w > 0) min(w, hh) else hh

            val sel: String
            val sz: Long
            val approx: Boolean
            if (pv != null && bestA != null) {
                sel = "bv*[height=$hh][vcodec^=avc1]+ba[ext=m4a]/bv*[height=$hh]+ba/" +
                    "b[height=$hh]/b[height<=$hh]/b"
                sz = (sizeOf(pv, dur) ?: 0L) + (aSize ?: 0L)
                approx = true
            } else if (pp != null) {
                sel = "b[height=$hh][ext=mp4]/b[height=$hh]/b[height<=$hh]/b"
                sz = sizeOf(pp, dur) ?: 0L
                approx = pp.l("filesize") == null
            } else {
                continue
            }
            opts.add(Opt("v$hh", "video", "${short}p", badgeFor(short), if (sz > 0) sz else null, approx, sel))
        }

        if (opts.isEmpty()) {
            opts.add(Opt("best", "video", "Best", "", null, true, "b/best"))
        }
        if (bestA != null) {
            opts.add(Opt("audio", "audio", "M4A", "Audio", aSize, true, "ba[ext=m4a]/ba/b"))
        }
        opts.add(Opt("mp3", "audio", "MP3", "Audio", aSize, true, "ba/b", mp3 = true))
        return opts
    }

    // ---------------------------------------------------------------- info

    fun getInfo(url: String): Cached {
        val now = System.currentTimeMillis()
        infoCache[url]?.let { if (now - it.t < INFO_TTL) return it }

        val req = YoutubeDLRequest(url)
        req.addOption("--dump-single-json")
        req.addOption("--no-playlist")
        req.addOption("--no-warnings")
        req.addOption("--ignore-no-formats-error")
        val resp = YoutubeDL.getInstance().execute(req)

        val txt = resp.out
        val start = txt.indexOf('{')
        if (start < 0) throw IllegalStateException("Video info nahi mili.")
        val data = JSONObject(txt.substring(start))

        val meta = JSONObject()
        meta.put("title", data.s("title") ?: "Video")
        meta.put("thumbnail", data.s("thumbnail") ?: JSONObject.NULL)
        meta.put("duration", data.d("duration") ?: JSONObject.NULL)
        meta.put("uploader", data.s("uploader") ?: JSONObject.NULL)
        meta.put("platform", data.s("extractor_key") ?: JSONObject.NULL)

        val c = Cached(now, meta, buildOptions(data))
        infoCache[url] = c
        return c
    }

    fun infoJson(c: Cached): JSONObject {
        val o = JSONObject(c.meta.toString())
        val arr = JSONArray()
        for (op in c.opts) {
            arr.put(
                JSONObject()
                    .put("id", op.id)
                    .put("kind", op.kind)
                    .put("label", op.label)
                    .put("badge", op.badge)
                    .put("size", op.size ?: JSONObject.NULL)
                    .put("approx", op.approx)
            )
        }
        o.put("options", arr)
        o.put("ffmpeg", true)
        return o
    }

    // ---------------------------------------------------------------- download jobs

    private fun purge() {
        val now = System.currentTimeMillis()
        for ((id, j) in jobs) {
            if (now - j.t > JOB_TTL) {
                j.dir.deleteRecursively()
                jobs.remove(id)
            }
        }
        for ((u, c) in infoCache) {
            if (now - c.t > INFO_TTL) infoCache.remove(u)
        }
    }

    fun start(url: String, qid: String): String {
        val c = getInfo(url)
        val opt = c.opts.firstOrNull { it.id == qid }
            ?: throw IllegalArgumentException("Quality nahi mili, dobara fetch karo.")
        purge()

        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val dir = File(appContext.cacheDir, "dl/$id").apply { mkdirs() }
        val job = Job(id, dir)
        job.expected = opt.size
        jobs[id] = job

        val title = c.meta.optString("title", "video")
        thread(name = "dl-$id") { runJob(job, url, opt, title) }
        thread(name = "watch-$id") { watch(job, opt.needsMerge) }
        return id
    }

    private fun runJob(job: Job, url: String, opt: Opt, title: String) {
        val req = YoutubeDLRequest(url)
        req.addOption("-f", opt.sel)
        req.addOption("--no-playlist")
        req.addOption("-o", File(job.dir, "%(id)s.%(ext)s").absolutePath)
        req.addOption("--max-filesize", "${MAX_MB}M")
        req.addOption("--concurrent-fragments", "4")
        req.addOption("--retries", "5")
        req.addOption("--fragment-retries", "5")
        req.addOption("--no-mtime")
        if (opt.kind == "video") req.addOption("--merge-output-format", "mp4")
        if (opt.mp3) {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption("--audio-quality", "192K")
        }

        try {
            YoutubeDL.getInstance().execute(req, job.id)

            val out = job.dir.listFiles()?.filter {
                it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".temp")
            }.orEmpty()
            val file = out.maxByOrNull { it.length() }
                ?: throw IllegalStateException("File save nahi hui (size limit $MAX_MB MB se zyada ho sakti hai).")

            synchronized(job) {
                job.path = file
                job.name = safeName(title) + "." + file.extension.ifEmpty { "mp4" }
                job.size = file.length()
                job.done = file.length()
                job.total = file.length()
                job.percent = 100.0
                job.speed = null
                job.eta = 0
                job.stage = "done"
                job.finished = true
            }
        } catch (e: Throwable) {
            synchronized(job) {
                if (job.cancel) {
                    job.stage = "cancelled"
                } else {
                    e.printStackTrace()
                    job.error = cleanErr(e)
                    job.stage = "error"
                }
                job.finished = true
            }
        }
    }

    /** Live progress: job folder ki files ka size dekhta rehta hai (library ke callback par depend nahi). */
    private fun watch(job: Job, needsMerge: Boolean) {
        var lastDone = 0L
        var lastT = System.currentTimeMillis()
        var speed = 0.0
        while (true) {
            try {
                Thread.sleep(500)
            } catch (ignored: InterruptedException) {
                return
            }
            val now = System.currentTimeMillis()
            val onDisk = job.dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

            synchronized(job) {
                if (job.finished) return
                val done = max(onDisk, job.done)
                val dt = (now - lastT) / 1000.0
                val inst = if (dt > 0) (done - lastDone) / dt else 0.0
                speed = if (speed == 0.0) inst else speed * 0.6 + inst * 0.4
                lastDone = done
                lastT = now

                val expected = job.expected ?: 0L
                val total = max(expected, done)
                job.done = done
                job.total = total
                job.speed = if (speed > 1) speed else null
                job.percent = if (expected > 0) min(99.0, done * 100.0 / expected) else 0.0
                job.eta = if (speed > 1 && total > done) ((total - done) / speed).toLong() else null
                job.stage = when {
                    needsMerge && expected > 0 && done >= expected * 0.985 -> "merging"
                    done > 0 -> "downloading"
                    else -> "starting"
                }
            }
        }
    }

    fun cancel(id: String) {
        val j = jobs[id] ?: return
        j.cancel = true
        try {
            YoutubeDL.getInstance().destroyProcessById(id)
        } catch (ignored: Exception) {
        }
    }
}
