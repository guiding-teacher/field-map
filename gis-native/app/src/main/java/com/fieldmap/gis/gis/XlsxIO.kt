package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.ParsedLayer
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** قارئ XLSX مبسط (الورقة الأولى): نصوص مشتركة، أرقام، نصوص مضمنة. لا يعتمد مكتبات ثقيلة */
object XlsxIO {
    private fun colIndex(ref: String): Int {
        var n = 0
        for (ch in ref) { if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else if (ch in 'a'..'z') n = n * 26 + (ch - 'a' + 1) else break }
        return n - 1
    }

    fun rows(bytes: ByteArray): Pair<List<List<String>>, Int> {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) { val e = z.nextEntry ?: break; if (e.name.startsWith("xl/") && e.name.endsWith(".xml") || e.name.endsWith(".rels")) entries[e.name] = z.readBytes() }
        }
        val shared = entries["xl/sharedStrings.xml"]?.let { b -> XmlDom.parse(b).children("si").map { si -> si.deep("t").joinToString("") { it.text.toString() } } } ?: emptyList()
        val sheets = entries.keys.filter { Regex("xl/worksheets/sheet\\d+\\.xml").matches(it) }.sortedBy { Regex("\\d+").find(it.substringAfterLast('/'))!!.value.toInt() }
        val first = sheets.firstOrNull() ?: throw IllegalArgumentException("لا توجد أوراق في ملف XLSX")
        val out = ArrayList<List<String>>()
        for (row in XmlDom.parse(entries[first]!!).deep("row")) {
            val cells = ArrayList<String>()
            for (c in row.children("c")) {
                val idx = colIndex(c.attrs["r"] ?: "")
                while (cells.size < idx) cells.add("")
                val v = c.childText("v")
                val t = c.attrs["t"]
                val value = when (t) {
                    "s" -> v?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                    "inlineStr" -> c.deep("t").joinToString("") { it.text.toString() }
                    "b" -> if (v == "1") "true" else "false"
                    else -> v ?: ""
                }
                if (idx >= 0 && idx < cells.size) cells[idx] = value else cells.add(value)
            }
            if (cells.any { it.isNotBlank() }) out.add(cells)
        }
        return out to sheets.size
    }

    fun parse(bytes: ByteArray, baseName: String): List<ParsedLayer> {
        val (r, n) = rows(bytes)
        val layers = CsvIO.fromRows(r, baseName, false, "XLSX")
        return if (n > 1) layers.map { ParsedLayer(it.name, it.kind, it.fields, it.features, it.crs, it.source, it.warnings + "الملف يحوي $n أوراق — قرئت الأولى فقط") } else layers
    }
}
