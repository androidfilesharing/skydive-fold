package com.skydive.fold.core.device

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Pure-Kotlin Rp 0 (<5ms) instant calculator & unit converter for Indonesian and English voice commands.
 * Supports:
 * - Arithmetic: "hitung 150000 kali 15", "berapa 250 ribu dibagi 4", "18 persen dari 450000", "(120 + 80) * 3"
 * - Length, Mass, Temperature, Data Size, and Time unit conversions.
 */
object QuickUtilityEngine {

    private val idSymbols = DecimalFormatSymbols(Locale.forLanguageTag("id-ID")).apply {
        groupingSeparator = '.'
        decimalSeparator = ','
    }
    // DecimalFormat is NOT thread-safe -> use ThreadLocal instances
    private val intFormat = ThreadLocal.withInitial { DecimalFormat("#,##0", idSymbols) }
    private val decFormat = ThreadLocal.withInitial { DecimalFormat("#,##0.##", idSymbols) }

    fun tryEvaluate(rawLower: String): String? {
        val s = rawLower.trim()
        if (s.isEmpty() || s.length > 90) return null
        // Never intercept explicit "buka kalkulator ..." requests
        if (s.contains("kalkulator") || s.contains("calculator")) return null

        tryUnitConversion(s)?.let { return it }
        tryPercentageOf(s)?.let { return it }
        tryArithmetic(s)?.let { return it }
        return null
    }

    private fun tryPercentageOf(s: String): String? {
        val pctRegex = Regex(
            "^(?:(?:berapa|hitung|hasil)\\s+)?(\\d+(?:[.,]\\d+)?)\\s*(?:%|persen|percent)\\s+(?:dari|of)\\s+(\\d+(?:[.,]\\d+)?)(?:\\s*(ribu|rb|juta|jt|miliar|milyar))?$"
        )
        val m = pctRegex.find(s) ?: return null
        val pct = parseNumber(m.groupValues[1], "") ?: return null
        val base = parseNumber(m.groupValues[2], m.groupValues[3]) ?: return null
        val result = (pct / 100.0) * base
        return "${formatNumber(pct)}% dari ${formatNumber(base)} = ${formatNumber(result)}"
    }

    private fun tryUnitConversion(s: String): String? {
        val convRegex = Regex(
            "^(?:(?:konversi|ubah|berapa|convert)\\s+)?(-?(?:\\d{1,3}(?:\\.\\d{3})+(?:,\\d+)?|\\d+(?:[.,]\\d+)?))\\s*(km|kilometer|m|meter|cm|centimeter|sentimeter|mm|milimeter|mil|mile|miles|inci|inch|kaki|ft|feet|kg|kilogram|kilo|g|gr|gram|mg|ons|oz|ounce|ounces|lb|lbs|pon|c|celcius|celsius|derajat\\s+celcius|derajat\\s+celsius|f|fahrenheit|derajat\\s+fahrenheit|k|kelvin|tb|terabyte|gb|gigabyte|mb|megabyte|kb|kilobyte|jam|hour|hours|menit|minute|minutes|detik|second|seconds)\\s+(?:ke|jadi|to|in|=|sama dengan berapa)\\s+(km|kilometer|m|meter|cm|centimeter|sentimeter|mm|milimeter|mil|mile|miles|inci|inch|kaki|ft|feet|kg|kilogram|kilo|g|gr|gram|mg|ons|oz|ounce|ounces|lb|lbs|pon|c|celcius|celsius|derajat\\s+celcius|derajat\\s+celsius|f|fahrenheit|derajat\\s+fahrenheit|k|kelvin|tb|terabyte|gb|gigabyte|mb|megabyte|kb|kilobyte|jam|hour|hours|menit|minute|minutes|detik|second|seconds)$"
        )
        val m = convRegex.find(s) ?: return null
        val value = parseNumber(m.groupValues[1], "") ?: return null
        val from = canonicalUnit(m.groupValues[2])
        val to = canonicalUnit(m.groupValues[3])
        if (from == to) return "${formatNumber(value)} $from = ${formatNumber(value)} $to"

        // Temperature
        if (from in setOf("°C", "°F", "K") && to in setOf("°C", "°F", "K")) {
            val c = when (from) {
                "°C" -> value
                "°F" -> (value - 32.0) * 5.0 / 9.0
                else -> value - 273.15
            }
            val out = when (to) {
                "°C" -> c
                "°F" -> c * 9.0 / 5.0 + 32.0
                else -> c + 273.15
            }
            return "${formatNumber(value)} $from = ${formatNumber(out)} $to"
        }

        val lengthMeters = mapOf(
            "km" to 1000.0, "m" to 1.0, "cm" to 0.01, "mm" to 0.001,
            "mil" to 1609.344, "inci" to 0.0254, "ft" to 0.3048
        )
        val massGrams = mapOf(
            "kg" to 1000.0, "g" to 1.0, "mg" to 0.001,
            "ons" to 100.0, "oz" to 28.349523125, "lb" to 453.59237
        )
        val dataBytes = mapOf(
            "TB" to 1024.0.pow(4), "GB" to 1024.0.pow(3),
            "MB" to 1024.0.pow(2), "KB" to 1024.0
        )
        val timeSecs = mapOf(
            "jam" to 3600.0, "menit" to 60.0, "detik" to 1.0
        )

        val tables = listOf(lengthMeters, massGrams, dataBytes, timeSecs)
        for (tbl in tables) {
            val fMul = tbl[from]
            val tMul = tbl[to]
            if (fMul != null && tMul != null) {
                val res = (value * fMul) / tMul
                return "${formatNumber(value)} $from = ${formatNumber(res)} $to"
            }
        }
        return null
    }

    private fun canonicalUnit(raw: String): String {
        return when (raw.trim().replace(Regex("\\s+"), " ")) {
            "km", "kilometer" -> "km"
            "m", "meter" -> "m"
            "cm", "centimeter", "sentimeter" -> "cm"
            "mm", "milimeter" -> "mm"
            "mil", "mile", "miles" -> "mil"
            "inci", "inch" -> "inci"
            "kaki", "ft", "feet" -> "ft"
            "kg", "kilogram", "kilo" -> "kg"
            "g", "gr", "gram" -> "g"
            "mg" -> "mg"
            "ons" -> "ons"
            "oz", "ounce", "ounces" -> "oz"
            "lb", "lbs", "pon" -> "lb"
            "c", "celcius", "celsius", "derajat celcius", "derajat celsius" -> "°C"
            "f", "fahrenheit", "derajat fahrenheit" -> "°F"
            "k", "kelvin" -> "K"
            "tb", "terabyte" -> "TB"
            "gb", "gigabyte" -> "GB"
            "mb", "megabyte" -> "MB"
            "kb", "kilobyte" -> "KB"
            "jam", "hour", "hours" -> "jam"
            "menit", "minute", "minutes" -> "menit"
            "detik", "second", "seconds" -> "detik"
            else -> raw
        }
    }

    private fun tryArithmetic(s: String): String? {
        var expr = s
            .replace(Regex("^(?:hitung(?:kan)?|berapa(?:\\s+hasil)?|hasil(?:\\s+dari)?|calculate|compute)\\s+"), "")
            .trim()
        if (expr.isEmpty()) return null

        // Replace Indonesian magnitude words attached to numbers ("250 ribu" -> "250000")
        expr = Regex("(\\d+(?:[.,]\\d+)?)\\s*(miliar|milyar|juta|jt|ribu|rb)\\b").replace(expr) { m ->
            val v = parseNumber(m.groupValues[1], m.groupValues[2]) ?: return@replace m.value
            if (abs(v - v.roundToLong()) < 1e-9) v.roundToLong().toString() else v.toString()
        }

        // Normalize Indonesian/English operator words to symbols
        expr = expr
            .replace(Regex("\\b(?:ditambah|tambah|plus)\\b"), "+")
            .replace(Regex("\\b(?:dikurangi|dikurang|kurang|minus)\\b"), "-")
            .replace(Regex("\\b(?:dikali|kali|times)\\b"), "*")
            .replace(Regex("\\b(?:dibagi|bagi|divided by)\\b"), "/")
            .replace(Regex("\\b(?:pangkat)\\b"), "^")
            .replace('×', '*')
            .replace('÷', '/')
            .replace(Regex("(\\d)\\s*[xX]\\s*(\\d)"), "$1*$2")
            // Strip thousand-separator dots like 150.000 -> 150000
            .replace(Regex("(?<=\\d)\\.(?=\\d{3}(?:\\D|$))"), "")
            .replace(',', '.')
            .trim()

        // Must contain at least one binary arithmetic operator and ONLY valid math tokens
        if (!Regex("[+\\-*/^]").containsMatchIn(expr)) return null
        if (!Regex("^[0-9.+\\-*/^()\\s]+$").matches(expr)) return null
        // Exclude phone numbers / dates (e.g. "0812-3456-7890", "17-12-2026", "2026-12-17")
        if (Regex("^0\\d{2,}-\\d+").containsMatchIn(expr)) return null
        if (Regex("^\\d{1,4}-\\d{1,2}-\\d{2,4}$").matches(expr)) return null

        val result = evalExpression(expr) ?: return null
        if (result.isNaN() || result.isInfinite()) return null

        val prettyExpr = expr
            .replace("*", " × ")
            .replace("/", " ÷ ")
            .replace("+", " + ")
            .replace("-", " - ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return "$prettyExpr = ${formatNumber(result)}"
    }

    private fun parseNumber(rawNum: String, unit: String): Double? {
        val cleaned = rawNum
            .replace(Regex("(?<=\\d)\\.(?=\\d{3}(?:\\D|$))"), "")
            .replace(',', '.')
        val base = cleaned.toDoubleOrNull() ?: return null
        val mul = when (unit.lowercase(Locale.ROOT)) {
            "ribu", "rb" -> 1_000.0
            "juta", "jt" -> 1_000_000.0
            "miliar", "milyar" -> 1_000_000_000.0
            else -> 1.0
        }
        return base * mul
    }

    fun formatNumber(v: Double): String {
        return if (abs(v - v.roundToLong()) < 1e-6 && abs(v) < 1e15) {
            intFormat.get()!!.format(v.roundToLong())
        } else {
            decFormat.get()!!.format(v)
        }
    }

    private fun evalExpression(str: String): Double? {
        return ExprParser(str.replace(" ", "")).parse()
    }

    private class ExprParser(private val clean: String) {
        private var pos = 0

        fun parse(): Double? {
            val value = parseAddSub() ?: return null
            return if (pos == clean.length) value else null
        }

        private fun peek(): Char = if (pos < clean.length) clean[pos] else '\u0000'

        private fun eat(c: Char): Boolean {
            if (peek() == c) {
                pos++
                return true
            }
            return false
        }

        private fun parseAddSub(): Double? {
            var x = parseMulDiv() ?: return null
            while (true) {
                x = when {
                    eat('+') -> x + (parseMulDiv() ?: return null)
                    eat('-') -> x - (parseMulDiv() ?: return null)
                    else -> return x
                }
            }
        }

        private fun parseMulDiv(): Double? {
            var x = parseFactor() ?: return null
            while (true) {
                x = when {
                    eat('*') -> x * (parseFactor() ?: return null)
                    eat('/') -> {
                        val d = parseFactor() ?: return null
                        if (d == 0.0) return null
                        x / d
                    }
                    else -> return x
                }
            }
        }

        private fun parseFactor(): Double? {
            if (eat('+')) return parseFactor()
            if (eat('-')) return parseFactor()?.let { -it }
            val start = pos
            val x: Double = if (eat('(')) {
                val inner = parseAddSub() ?: return null
                if (!eat(')')) return null
                inner
            } else {
                while (peek() in '0'..'9' || peek() == '.') pos++
                if (pos == start) return null
                clean.substring(start, pos).toDoubleOrNull() ?: return null
            }
            return if (eat('^')) {
                val exp = parseFactor() ?: return null
                x.pow(exp)
            } else {
                x
            }
        }
    }
}
