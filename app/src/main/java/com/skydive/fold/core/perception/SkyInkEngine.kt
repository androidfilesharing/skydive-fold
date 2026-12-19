package com.skydive.fold.core.perception

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.OutputStream

data class SkyInkStroke(
    val colorIndex: Int,
    val widthUnits: Int,
    val points: List<Pair<Int, Int>>
) {
    val argbColor: Int
        get() = SkyInkPalette.colorFor(colorIndex)

    fun durationMs(): Long {
        val segs = (points.size - 1).coerceAtLeast(1)
        return (130L + segs * 42L).coerceIn(150L, 820L)
    }

    /**
     * Builds a smooth quadratic midpoint spline inside `pageRect` (inset with 7.5% breathing margin).
     */
    fun buildFullAndroidPath(pageRect: RectF): Path {
        val path = Path()
        if (points.isEmpty()) return path
        fun mapX(x: Int) = pageRect.left + (x.coerceIn(0, 100) / 100f) * pageRect.width()
        fun mapY(y: Int) = pageRect.top + (y.coerceIn(0, 100) / 100f) * pageRect.height()

        val p0 = points[0]
        val sx = mapX(p0.first)
        val sy = mapY(p0.second)
        path.moveTo(sx, sy)
        if (points.size == 1) {
            path.lineTo(sx + 0.5f, sy + 0.5f)
            return path
        }
        if (points.size == 2) {
            val p1 = points[1]
            path.lineTo(mapX(p1.first), mapY(p1.second))
            return path
        }
        for (i in 1 until points.lastIndex) {
            val currX = mapX(points[i].first)
            val currY = mapY(points[i].second)
            val nextX = mapX(points[i + 1].first)
            val nextY = mapY(points[i + 1].second)
            path.quadTo(currX, currY, (currX + nextX) * 0.5f, (currY + nextY) * 0.5f)
        }
        val last = points.last()
        path.lineTo(mapX(last.first), mapY(last.second))
        return path
    }
}

object SkyInkPalette {
    private val COLORS = intArrayOf(
        0xFF222136.toInt(), // 0: Cozy Plum Ink
        0xFFEF5350.toInt(), // 1: Coral Rose
        0xFFF59E0B.toInt(), // 2: Warm Honey Gold
        0xFF10B981.toInt(), // 3: Mint Emerald
        0xFF0EA5E9.toInt(), // 4: Sky Cyan Blue
        0xFF8B5CF6.toInt(), // 5: Lavender Violet
        0xFFEC4899.toInt(), // 6: Sakura Pink
        0xFFFFFFFF.toInt()  // 7: Cloud White
    )

    fun colorFor(index: Int): Int = COLORS[index.coerceIn(0, COLORS.lastIndex)]
}

/**
 * Progressive character-by-character streaming parser for `"draw_strokes": [[color, width, x, y, ...], ...]`.
 * Emits each completed stroke immediately as its closing `]` arrives over SSE/WebSocket!
 */
class SkyInkStreamParser(
    private val onStrokesEmitted: (List<SkyInkStroke>) -> Unit
) {
    private val buffer = StringBuilder()
    private var foundArrayStart = false
    private var finished = false
    private var inRow = false
    private val rowBuffer = StringBuilder()
    private var totalStrokes = 0

    fun feed(delta: String) {
        if (finished || delta.isEmpty()) return
        val newlyCompleted = mutableListOf<SkyInkStroke>()

        for (ch in delta) {
            if (finished) break
            if (!foundArrayStart) {
                buffer.append(ch)
                if (buffer.length > 2048) {
                    val tail = buffer.substring(buffer.length - 256)
                    buffer.setLength(0)
                    buffer.append(tail)
                }
                val match = ARRAY_OPEN_REGEX.find(buffer)
                if (match != null) {
                    foundArrayStart = true
                    buffer.setLength(0)
                }
                continue
            }

            if (!inRow) {
                when {
                    ch == '[' -> {
                        inRow = true
                        rowBuffer.setLength(0)
                    }
                    ch == ']' -> {
                        finished = true
                    }
                }
            } else {
                if (ch == ']') {
                    inRow = false
                    parseSingleStrokeCsv(rowBuffer.toString())?.let { stroke ->
                        if (totalStrokes < MAX_STROKES) {
                            totalStrokes++
                            newlyCompleted.add(stroke)
                        }
                    }
                    rowBuffer.setLength(0)
                } else if (rowBuffer.length < 1024) {
                    rowBuffer.append(ch)
                }
            }
        }

        if (newlyCompleted.isNotEmpty()) {
            onStrokesEmitted(newlyCompleted)
        }
    }

    companion object {
        const val MAX_STROKES = 48
        private val ARRAY_OPEN_REGEX = Regex(""""draw_strokes"\s*:\s*\[""")

        fun parseSingleStrokeCsv(csv: String): SkyInkStroke? {
            val tokens = csv.split(',').mapNotNull { it.trim().toIntOrNull() }
            return parseSingleStrokeInts(tokens)
        }

        fun parseSingleStrokeInts(values: List<Int>): SkyInkStroke? {
            // Minimum: [color, width, x1, y1] (4 integers) and even remaining coordinate count
            if (values.size < 4 || (values.size - 2) % 2 != 0) return null
            val color = values[0].coerceIn(0, 7)
            val width = values[1].coerceIn(1, 10)
            val pts = ArrayList<Pair<Int, Int>>((values.size - 2) / 2)
            var i = 2
            while (i + 1 < values.size && pts.size < 80) {
                pts.add(values[i].coerceIn(0, 100) to values[i + 1].coerceIn(0, 100))
                i += 2
            }
            return if (pts.isNotEmpty()) SkyInkStroke(color, width, pts) else null
        }

        fun parseStrokeMatrix(rows: List<List<Int>>): List<SkyInkStroke> {
            return rows.take(MAX_STROKES).mapNotNull { parseSingleStrokeInts(it) }
        }
    }
}

data class SkyInkSession(
    val id: Long = System.currentTimeMillis(),
    val title: String = "Gambar Sky",
    val strokes: List<SkyInkStroke> = emptyList(),
    val isStreaming: Boolean = false,
    val savedNotice: String = ""
)

object SkyInkController {
    private const val EXPORT_PX = 2048

    private val _session = MutableStateFlow<SkyInkSession?>(null)
    val session: StateFlow<SkyInkSession?> = _session.asStateFlow()

    fun beginStreamingSession(title: String = "Sky sedang menggambar...") {
        _session.value = SkyInkSession(
            title = title,
            strokes = emptyList(),
            isStreaming = true
        )
    }

    fun appendStreamedStrokes(more: List<SkyInkStroke>) {
        if (more.isEmpty()) return
        _session.update { cur ->
            val base = cur ?: SkyInkSession(isStreaming = true)
            base.copy(strokes = (base.strokes + more).take(SkyInkStreamParser.MAX_STROKES))
        }
    }

    fun finishWithValidatedStrokes(finalStrokes: List<SkyInkStroke>, title: String) {
        if (finalStrokes.isEmpty()) return
        _session.update { cur ->
            val id = cur?.id ?: System.currentTimeMillis()
            SkyInkSession(
                id = id,
                title = title.ifBlank { "${finalStrokes.size} goresan selesai!" },
                strokes = finalStrokes,
                isStreaming = false
            )
        }
    }

    fun dismiss() {
        _session.value = null
    }

    fun renderHighResPng(strokes: List<SkyInkStroke>, output: OutputStream): Boolean {
        if (strokes.isEmpty()) return false
        val bitmap = Bitmap.createBitmap(EXPORT_PX, EXPORT_PX, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val sheet = RectF(0f, 0f, EXPORT_PX.toFloat(), EXPORT_PX.toFloat())
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, EXPORT_PX.toFloat(),
                    0xFFFFFEFA.toInt(), 0xFFFFF5EB.toInt(),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(sheet, bgPaint)

            val inset = EXPORT_PX * 0.075f
            val page = RectF(inset, inset, EXPORT_PX - inset, EXPORT_PX - inset)
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val scaleUnit = page.width() / 160f
            val pm = PathMeasure()
            for (s in strokes) {
                strokePaint.color = s.argbColor
                strokePaint.strokeWidth = (s.widthUnits * scaleUnit).coerceAtLeast(6f)
                val p = s.buildFullAndroidPath(page)
                pm.setPath(p, false)
                canvas.drawPath(p, strokePaint)
            }
            return bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        } finally {
            bitmap.recycle()
        }
    }

    fun saveCurrentToGallery(context: Context): Boolean {
        val current = _session.value ?: return false
        if (current.strokes.isEmpty()) return false
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val fileName = "SkyArt-${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Skydive")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        var itemUri: Uri? = null
        var ok = false
        try {
            itemUri = resolver.insert(collection, values) ?: return false
            val wrote = resolver.openOutputStream(itemUri, "w")?.use { out ->
                renderHighResPng(current.strokes, out)
            } == true
            if (!wrote) return false
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            ok = resolver.update(itemUri, values, null, null) == 1
            if (ok) {
                _session.update { it?.copy(savedNotice = "Tersimpan di Galeri (Pictures/Skydive)") }
            }
            return ok
        } catch (_: Throwable) {
            return false
        } finally {
            if (!ok && itemUri != null) {
                runCatching { resolver.delete(itemUri, null, null) }
            }
        }
    }
}
