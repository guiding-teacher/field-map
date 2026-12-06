package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.ParsedLayer
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** CSV بترميز UTF-8 أو windows-1256 العربي، مع اكتشاف أعمدة الإحداثيات */
object CsvIO {
    private val gf = GeometryFactory()

    fun decode(bytes: ByteArray): String {
        val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            dec.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("﻿")
        } catch (e: CharacterCodingException) {
            String(bytes, charset("windows-1256"))
        }
    }

    fun detectDelimiter(text: String): Char {
        val line = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return ','
        return listOf(',', ';', '\t').maxByOrNull { d -> line.count { it == d } } ?: ','
    }

    fun parseRows(text: String, d: Char): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cur = StringBuilder()
        var q = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                q && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cur.append('"'); i++ }
                ch == '"' -> q = !q
                !q && ch == d -> { row.add(cur.toString()); cur.setLength(0) }
                !q && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(cur.toString()); cur.setLength(0)
                    if (row.any { it.isNotBlank() }) rows.add(row)
                    row = ArrayList()
                }
                else -> cur.append(ch)
            }
            i++
        }
        row.add(cur.toString())
        if (row.any { it.isNotBlank() }) rows.add(row)
        return rows
    }

    /** يحول الأرقام العربية الهندية والفواصل العربية */
    fun normalizeNumber(s: String): String {
        val sb = StringBuilder()
        for (ch in s.trim()) sb.append(when (ch) {
            in '٠'..'٩' -> '0' + (ch - '٠')
            in '۰'..'۹' -> '0' + (ch - '۰')
            '٫', '،' -> '.'
            else -> ch
        })
        return sb.toString().replace(" ", "")
    }

    fun toDouble(s: String, comma: Boolean): Double? {
        var t = normalizeNumber(s)
        if (comma) t = t.replace(',', '.')
        return t.toDoubleOrNull()
    }

    private fun key(h: String) = h.trim().lowercase().replace("_", "").replace(" ", "").replace("ـ", "")

    fun isLat(h: String): Boolean {
        val k = key(h)
        return k in setOf("lat", "latitude", "y", "ycoord", "latdd", "latitud", "ycoordinate") || k.contains("عرض") || k.contains("لاتي") || k.contains("الاتي") || k.contains("لاتيود")
    }

    fun isLng(h: String): Boolean {
        val k = key(h)
        return k in setOf("lon", "lng", "long", "longitude", "x", "xcoord", "londd", "longitud", "xcoordinate") || k.contains("طول") || k.contains("لاند") || k.contains("لونج")
    }

    fun parse(bytes: ByteArray, baseName: String): List<ParsedLayer> {
        val text = decode(bytes)
        val d = detectDelimiter(text)
        return fromRows(parseRows(text, d), baseName, d == ';' || d == '\t', "CSV")
    }

    /** يبني الطبقات من صفوف نصية (CSV أو XLSX) */
    fun fromRows(rows: List<List<String>>, baseName: String, comma: Boolean, source: String): List<ParsedLayer> {
        if (rows.size < 2) throw IllegalArgumentException("الملف لا يحتوي على بيانات")
        val head = rows[0].mapIndexed { i, h -> h.trim().ifEmpty { "col${i + 1}" } }
        val names = LayerBuilder.uniqueNames(head)
        val latI = names.indexOfFirst { isLat(it) }
        val lngI = names.indexOfFirst { isLng(it) }
        val warnings = ArrayList<String>()
        // تحويل الأعمدة الرقمية فقط إذا كانت كل قيمها رقمية وبلا أصفار بادئة
        val body = rows.drop(1)
        val numeric = names.indices.map { c ->
            val vals = body.mapNotNull { it.getOrNull(c)?.trim()?.takeIf { v -> v.isNotEmpty() } }
            vals.isNotEmpty() && vals.all { v -> toDouble(v, comma) != null && !(v.length > 1 && v.startsWith("0") && !v.startsWith("0.") && !v.startsWith("0,")) }
        }
        val raw = ArrayList<RawFeature>()
        var bad = 0
        body.forEachIndexed { r, cells ->
            val attrs = LinkedHashMap<String, Any?>()
            names.forEachIndexed { c, n ->
                val v = cells.getOrNull(c)?.trim()
                attrs[n] = if (v.isNullOrEmpty()) null else if (numeric[c]) toDouble(v, comma)?.let { x -> if (x == Math.floor(x) && Math.abs(x) < 1e15 && !v.contains('.') && !v.contains(',')) x.toLong() else x } else v
            }
            if (latI >= 0 && lngI >= 0) {
                val lat = cells.getOrNull(latI)?.let { toDouble(it, comma) }
                val lng = cells.getOrNull(lngI)?.let { toDouble(it, comma) }
                if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) { bad++; if (bad <= 3) warnings.add("السطر ${r + 2}: إحداثيات غير صالحة") }
                else raw.add(RawFeature(gf.createPoint(Coordinate(lng, lat)), attrs))
            } else raw.add(RawFeature(null, attrs))
        }
        if (bad > 3) warnings.add("إجمالي الأسطر المتخطاة: $bad")
        if (latI < 0 || lngI < 0) warnings.add("لم يعثر على عمودي خط العرض والطول — سيضاف كجدول بلا هندسة")
        return LayerBuilder.build(baseName, source, Crs.WGS84, raw, warnings)
    }
}
