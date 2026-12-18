package com.cappielloantonio.tempo.util

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import com.cappielloantonio.tempo.App
import com.cappielloantonio.tempo.model.Download
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A tree chosen by the user holds regular audio files. Existing cache requests stay on Media3. */
object DownloadFolder {
    private const val MARK = "allplay-tree-v1:"
    private val context get() = App.getContext()
    private val prefs get() = context.getSharedPreferences("download_documents", 0)
    private val http = OkHttpClient.Builder().readTimeout(40, TimeUnit.SECONDS).build()

    @JvmStatic fun current(): Uri? = prefs.getString("tree", null)?.let { Uri.parse(it) }
    @JvmStatic fun localUri(id: String): Uri? = prefs.getString("file:$id", null)?.let { Uri.parse(it) }

    @JvmStatic fun select(tree: Uri?) {
        if (tree != null) {
            require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
            context.contentResolver.takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        // Keep older grants while already downloaded files still live in those directories.
        prefs.edit().putString("tree", tree?.toString()).apply()
    }

    @JvmStatic fun data(song: Download): ByteArray {
        val tree = current() ?: return song.id.toByteArray()
        val title = listOfNotNull(song.artist, song.title).joinToString(" - ")
            .replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trim(' ', '.').take(52).ifBlank { "AllPlay" }
        val payload = JSONObject().put("tree", tree.toString()).put("title", title)
            .put("suffix", song.suffix.orEmpty()).put("mime", song.contentType.orEmpty())
        return (MARK + payload).toByteArray()
    }

    @JvmStatic fun create(request: DownloadRequest): Downloader? {
        val data = String(request.data, Charsets.UTF_8)
        if (!data.startsWith(MARK)) return null
        return TreeDownload(request, JSONObject(data.removePrefix(MARK)))
    }

    private class TreeDownload(val request: DownloadRequest, val metadata: JSONObject) : Downloader {
        @Volatile private var canceled = false
        @Volatile private var active: okhttp3.Call? = null

        override fun download(progressListener: Downloader.ProgressListener?) {
            val resolver = context.contentResolver
            var partial: Uri? = null
            try {
                val tree = Uri.parse(metadata.getString("tree"))
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val call = http.newCall(Request.Builder().url(request.uri.toString()).build())
                active = call
                if (canceled) throw InterruptedException()
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body
                    val type = body.contentType()
                    if (type?.type == "text" || type?.subtype in listOf("xml", "json"))
                        throw IOException("Expected audio")
                    val mime = if (type?.type == "audio") "audio/${type.subtype}" else
                        metadata.optString("mime").takeIf { it.startsWith("audio/") } ?: "application/octet-stream"
                    val extension = when (mime) {
                        "audio/mpeg" -> "mp3"
                        "audio/mp4" -> "m4a"
                        else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                            ?: metadata.optString("suffix").takeIf { it.matches(Regex("[A-Za-z0-9]{1,6}")) } ?: "audio"
                    }
                    val name = metadata.getString("title") + "." + extension
                    val target = DocumentsContract.createDocument(resolver, parent, mime, name)
                        ?: throw IOException("Cannot create file")
                    partial = target
                    val total = body.contentLength()
                    var bytes = 0L
                    val input = body.byteStream()
                    val buffer = ByteArray(65536)
                    (resolver.openOutputStream(target, "w") ?: throw IOException("Cannot open file")).use { out ->
                        while (true) {
                            if (canceled || Thread.currentThread().isInterrupted) throw InterruptedException()
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                            bytes += count
                            progressListener?.onProgress(total, bytes, if (total > 0) bytes * 100f / total else -1f)
                        }
                    }
                    if (canceled) throw InterruptedException()
                    if (bytes == 0L || (total > 0 && bytes != total)) throw IOException("Incomplete file")
                    if (!prefs.edit().putString("file:${request.id}", target.toString()).commit())
                        throw IOException("Cannot store document reference")
                    partial = null
                }
            } catch (e: RuntimeException) {
                throw IOException("Cannot write selected download folder", e)
            } finally {
                active = null
                partial?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            }
        }

        override fun cancel() {
            canceled = true
            active?.cancel()
        }

        override fun remove() {
            // Files in a user-owned folder survive clearing the app cache.
            prefs.edit().remove("file:${request.id}").apply()
        }
    }
}
