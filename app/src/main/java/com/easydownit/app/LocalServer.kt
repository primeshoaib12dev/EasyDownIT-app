package com.easydownit.app

import android.content.res.AssetManager
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.net.URLEncoder

/**
 * Phone ke andar chalne wala chhota server (sirf 127.0.0.1).
 * Website ki files assets/web se deta hai aur wahi /api/* endpoints deta hai jo Flask server deta tha.
 */
class LocalServer(port: Int, private val assets: AssetManager) : NanoHTTPD("127.0.0.1", port) {

    private val pages = setOf(
        "youtube", "instagram", "tiktok", "twitter", "facebook", "reddit",
        "moj", "snapchat", "pinterest", "linkedin", "threads", "vimeo"
    )

    override fun serve(session: IHTTPSession): Response {
        return try {
            val uri = session.uri
            if (uri.startsWith("/api/")) api(session, uri) else static(uri)
        } catch (e: Exception) {
            e.printStackTrace()
            json(Response.Status.BAD_REQUEST, JSONObject().put("error", Engine.cleanErr(e)))
        }
    }

    // ------------------------------------------------------------ API

    private fun body(session: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val raw = files["postData"] ?: "{}"
        return try {
            JSONObject(raw)
        } catch (ignored: Exception) {
            JSONObject()
        }
    }

    private fun validUrl(u: String): Boolean {
        return try {
            val p = java.net.URI(u)
            (p.scheme == "http" || p.scheme == "https") && !p.host.isNullOrEmpty()
        } catch (ignored: Exception) {
            false
        }
    }

    private fun api(session: IHTTPSession, uri: String): Response {
        val method = session.method

        if (uri == "/api/info" && method == Method.POST) {
            val url = body(session).optString("url").trim()
            if (!validUrl(url)) {
                return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "Valid video link paste karo."))
            }
            return json(Response.Status.OK, Engine.infoJson(Engine.getInfo(url)))
        }

        if (uri == "/api/start" && method == Method.POST) {
            val b = body(session)
            val url = b.optString("url").trim()
            val q = b.optString("q")
            if (!validUrl(url)) {
                return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "Invalid link"))
            }
            return json(Response.Status.OK, JSONObject().put("id", Engine.start(url, q)))
        }

        if (uri.startsWith("/api/progress/")) {
            val j = Engine.jobs[uri.removePrefix("/api/progress/")]
                ?: return json(
                    Response.Status.NOT_FOUND,
                    JSONObject().put("error", "Job nahi mila (expire ho gaya).").put("stage", "error")
                )
            val o = JSONObject()
            synchronized(j) {
                o.put("stage", j.stage)
                o.put("percent", j.percent)
                o.put("done", j.done)
                o.put("total", j.total)
                o.put("speed", j.speed ?: JSONObject.NULL)
                o.put("eta", j.eta ?: JSONObject.NULL)
                o.put("error", j.error ?: JSONObject.NULL)
                o.put("name", j.name ?: JSONObject.NULL)
                o.put("size", j.size ?: JSONObject.NULL)
            }
            return json(Response.Status.OK, o)
        }

        if (uri.startsWith("/api/cancel/") && method == Method.POST) {
            Engine.cancel(uri.removePrefix("/api/cancel/"))
            return json(Response.Status.OK, JSONObject().put("ok", true))
        }

        if (uri.startsWith("/api/file/")) {
            val j = Engine.jobs[uri.removePrefix("/api/file/")]
            val f: File? = j?.path
            if (j == null || j.stage != "done" || f == null || !f.exists()) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "File ready nahi hai ya expire ho gayi.")
            }
            val name = j.name ?: f.name
            val res = newChunkedResponse(Response.Status.OK, "application/octet-stream", FileInputStream(f))
            res.addHeader(
                "Content-Disposition",
                "attachment; filename=\"" + name.replace(Regex("[^A-Za-z0-9._ -]"), "_") + "\"; filename*=UTF-8''" +
                    URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            )
            return res
        }

        return json(Response.Status.NOT_FOUND, JSONObject().put("error", "Not found"))
    }

    private fun json(st: Response.Status, o: JSONObject): Response {
        val r = newFixedLengthResponse(st, "application/json; charset=utf-8", o.toString())
        r.addHeader("Cache-Control", "no-store")
        return r
    }

    // ------------------------------------------------------------ static website files

    private fun mimeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "text/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "json" -> "application/json"
        "webmanifest" -> "application/manifest+json"
        "png" -> "image/png"
        "svg" -> "image/svg+xml"
        "ico" -> "image/x-icon"
        else -> "application/octet-stream"
    }

    private fun static(uri: String): Response {
        val clean = uri.trim('/').lowercase()
        val path = if (clean.isEmpty() || clean in pages) "index.html" else uri.trimStart('/')
        if (path.contains("..")) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
        return try {
            val res = newChunkedResponse(Response.Status.OK, mimeOf(path), assets.open("web/$path"))
            res.addHeader("Cache-Control", "no-cache")
            res
        } catch (ignored: FileNotFoundException) {
            newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
    }
}
