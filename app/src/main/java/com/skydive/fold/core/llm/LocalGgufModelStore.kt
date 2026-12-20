package com.skydive.fold.core.llm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream

data class ImportedGguf(
    val path: String,
    val fileName: String,
    val sizeBytes: Long,
    val sourceUri: String
)

/**
 * Imports a user-selected GGUF into app-private storage so llama.cpp can mmap a real path.
 * Uses Storage Access Framework; no all-files permission is required.
 */
object LocalGgufModelStore {
    private const val MODEL_DIR = "gguf"
    private const val MODEL_FILE = "selected-model.gguf"
    private const val MMPROJ_FILE = "selected-mmproj.gguf"

    fun persistReadPermission(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    fun importModel(context: Context, uri: Uri): ImportedGguf {
        return importGguf(context, uri, MODEL_FILE)
    }

    fun importMmproj(context: Context, uri: Uri): ImportedGguf {
        return importGguf(context, uri, MMPROJ_FILE)
    }

    fun clearModel(context: Context) {
        File(modelDir(context), MODEL_FILE).delete()
    }

    fun clearMmproj(context: Context) {
        File(modelDir(context), MMPROJ_FILE).delete()
    }

    fun modelsDir(context: Context): File = modelDir(context)

    fun libraryDir(context: Context): File = File(modelDir(context), "library").apply { mkdirs() }

    fun safeLibraryName(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.lowercase().endsWith(".gguf")) cleaned else "$cleaned.gguf"
    }

    fun listDownloaded(context: Context): List<ImportedGguf> {
        return libraryDir(context).listFiles()
            ?.filter { it.isFile && it.name.lowercase().endsWith(".gguf") && !it.name.lowercase().endsWith(".gguf.part") }
            ?.sortedBy { it.name.lowercase() }
            ?.map {
                ImportedGguf(
                    path = it.absolutePath,
                    fileName = it.name,
                    sizeBytes = it.length(),
                    sourceUri = it.absolutePath
                )
            }
            .orEmpty()
    }

    fun deleteDownloaded(context: Context, path: String): Boolean {
        val file = File(path)
        val library = libraryDir(context).canonicalFile
        val target = runCatching { file.canonicalFile }.getOrNull() ?: return false
        if (!target.path.startsWith(library.path)) return false
        return target.delete()
    }

    private fun importGguf(context: Context, uri: Uri, destName: String): ImportedGguf {
        persistReadPermission(context, uri)
        val displayName = queryDisplayName(context, uri).ifBlank { destName }
        if (!LocalGgufSettings.isGgufFileName(displayName) && !displayName.lowercase().endsWith(".gguf")) {
            throw IllegalArgumentException("Select a .gguf file.")
        }
        val dir = modelDir(context)
        val dest = File(dir, destName)
        context.contentResolver.openInputStream(uri).use { input ->
            if (input == null) throw IllegalStateException("Could not open the selected file.")
            val header = ByteArray(4)
            val read = input.read(header)
            if (read < 4 || !LocalGgufSettings.looksLikeGgufMagic(header)) {
                throw IllegalArgumentException("The selected file is not a GGUF model.")
            }
            FileOutputStream(dest).use { output ->
                output.write(header)
                input.copyTo(output)
            }
        }
        return ImportedGguf(
            path = dest.absolutePath,
            fileName = displayName,
            sizeBytes = dest.length(),
            sourceUri = uri.toString()
        )
    }

    private fun modelDir(context: Context): File {
        return File(context.filesDir, MODEL_DIR).apply { mkdirs() }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        val cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return it.getString(idx).orEmpty()
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }
}
