package com.skydive.fold.core.llm

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

data class GgufDownloadProgress(
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long
) {
    val percent: Int
        get() = if (totalBytes <= 0L) 0 else ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
}

class GgufModelDownloader(private val context: Context) {
    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var activeCall: okhttp3.Call? = null

    fun cancel() {
        cancelled.set(true)
        activeCall?.cancel()
    }

    suspend fun download(
        file: HfGgufFile,
        onProgress: suspend (GgufDownloadProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        cancelled.set(false)
        if (!HuggingFaceHostAllowlist.isAllowedHttpsUrl(file.downloadUrl)) {
            throw IllegalStateException("Blocked untrusted download host")
        }
        val library = LocalGgufModelStore.libraryDir(context)
        val free = GgufStorageGuard.freeBytes(library)
        val storage = GgufStorageGuard.check(file.sizeBytes, free)
        if (!storage.ok) throw IllegalStateException(storage.message)

        val dest = File(library, LocalGgufModelStore.safeLibraryName(file.fileName))
        val part = File(library, dest.name + ".part")
        if (part.exists()) part.delete()

        val request = Request.Builder()
            .url(file.downloadUrl)
            .header("User-Agent", "SkydiveFold-GgufHunter")
            .get()
            .build()
        val call = HuggingFaceGgufClient.httpClient().newCall(request)
        activeCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Download failed (${resp.code})")
                }
                val body = resp.body ?: throw IllegalStateException("Empty download body")
                val total = when {
                    file.sizeBytes > 0L -> file.sizeBytes
                    body.contentLength() > 0L -> body.contentLength()
                    else -> 0L
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            if (cancelled.get()) throw kotlinx.coroutines.CancellationException("Download cancelled")
                            val read = input.read(buf)
                            if (read < 0) break
                            output.write(buf, 0, read)
                            digest.update(buf, 0, read)
                            downloaded += read
                            onProgress(GgufDownloadProgress(file.fileName, downloaded, total))
                        }
                    }
                }
                if (file.sizeBytes > 0L && downloaded != file.sizeBytes) {
                    throw IllegalStateException("Downloaded size did not match the expected file size.")
                }
                val sha = digest.digest().joinToString("") { b -> "%02x".format(b) }
                if (!file.sha256.isNullOrBlank() && !sha.equals(file.sha256, ignoreCase = true)) {
                    throw IllegalStateException("SHA-256 did not match the Hugging Face checksum.")
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                dest
            }
        } catch (t: Throwable) {
            part.delete()
            if (cancelled.get()) throw kotlinx.coroutines.CancellationException("Download cancelled")
            Log.w(TAG, "GGUF download failed")
            throw t
        } finally {
            activeCall = null
        }
    }

    companion object {
        private const val TAG = "GgufDownloader"
    }
}
