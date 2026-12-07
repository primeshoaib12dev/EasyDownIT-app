package com.easydownit.app

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream

/** Finished file ko phone ke Downloads/EasyDownIt folder mein copy karta hai. */
object Saver {

    private const val FOLDER = "EasyDownIt"

    fun save(ctx: Context, job: Engine.Job?): String {
        val j = job ?: throw IllegalStateException("File ready nahi hai.")
        val src = j.path ?: throw IllegalStateException("File ready nahi hai.")
        if (!src.exists()) throw IllegalStateException("File expire ho gayi, dobara download karo.")
        val name = j.name ?: src.name
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveQ(ctx, src, name, mime)
        } else {
            saveLegacy(ctx, src, name)
        }
    }

    private fun saveQ(ctx: Context, src: File, name: String, mime: String): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Downloads folder mein file nahi ban saki.")
        try {
            resolver.openOutputStream(uri)!!.use { out ->
                FileInputStream(src).use { it.copyTo(out) }
            }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
        return "Downloads/$FOLDER/$name"
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(ctx: Context, src: File, name: String): String {
        if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw IllegalStateException("Storage permission do (Settings > Apps > EasyDownIt > Permissions).")
        }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        dir.mkdirs()
        var dest = File(dir, name)
        var n = 1
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        while (dest.exists()) {
            dest = File(dir, "$base ($n)" + if (ext.isNotEmpty()) ".$ext" else "")
            n++
        }
        src.copyTo(dest)
        MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), null, null)
        return "Downloads/$FOLDER/${dest.name}"
    }
}
