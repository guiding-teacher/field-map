package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.ParsedLayer
import org.locationtech.jts.algorithm.Orientation
import org.locationtech.jts.algorithm.PointLocation
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LinearRing
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** قارئ Shapefile: .shp + .dbf (+ .prj + .cpg). يدعم النقاط والخطوط والمضلعات وأشكالها Z/M */
object ShapefileIO {
    private val gf = GeometryFactory()

    class Result(val geoms: List<Geometry?>, val warnings: List<String>)

    fun parseShp(b: ByteArray): Result {
        val warnings = ArrayList<String>()
        if (b.size < 100) throw IllegalArgumentException("ملف .shp قصير أو تالف")
        val bb = ByteBuffer.wrap(b)
        bb.order(ByteOrder.BIG_ENDIAN)
        if (bb.getInt(0) != 9994) throw IllegalArgumentException("ليس ملف Shapefile صالحاً")
        val out = ArrayList<Geometry?>()
        var pos = 100
        var unsupported = 0
        while (pos + 8 <= b.size) {
            bb.order(ByteOrder.BIG_ENDIAN)
            val len = bb.getInt(pos + 4) * 2
            val start = pos + 8
            if (len < 4 || start + len > b.size) { warnings.add("الملف مبتور بعد ${out.size} سجلاً"); break }
            bb.order(ByteOrder.LITTLE_ENDIAN)
            val g = try { shape(bb, start, bb.getInt(start)) } catch (e: Exception) { unsupported++; null }
            out.add(g)
            pos = start + len
        }
        if (unsupported > 0) warnings.add("$unsupported سجلاً بشكل غير مدعوم أو تالف (مثل MultiPatch)")
        return Result(out, warnings)
    }

    private fun shape(bb: ByteBuffer, s: Int, type: Int): Geometry? {
        if (type == 31) throw IllegalArgumentException("MultiPatch غير مدعوم")
        val base = type % 10 // 1,3,5,8 مع Z/M تعطي نفس القاعدة
        return when (base) {
            0 -> null
            1 -> gf.createPoint(Coordinate(bb.getDouble(s + 4), bb.getDouble(s + 12)))
            8 -> {
                val n = bb.getInt(s + 36)
                gf.createMultiPointFromCoords(Array(n) { Coordinate(bb.getDouble(s + 40 + it * 16), bb.getDouble(s + 48 + it * 16)) })
            }
            3, 5 -> {
                val np = bb.getInt(s + 36)
                val n = bb.getInt(s + 40)
                val parts = IntArray(np) { bb.getInt(s + 44 + it * 4) }
                val ptsAt = s + 44 + np * 4
                val parts2 = (0 until np).map { i ->
                    val a = parts[i]
                    val z = if (i + 1 < np) parts[i + 1] else n
                    Array(z - a) { k -> Coordinate(bb.getDouble(ptsAt + (a + k) * 16), bb.getDouble(ptsAt + (a + k) * 16 + 8)) }
                }
                if (base == 3) lines(parts2) else polygons(parts2)
            }
            else -> throw IllegalArgumentException("نوع غير مدعوم $type")
        }
    }

    private fun lines(parts: List<Array<Coordinate>>): Geometry? {
        val ls = parts.filter { it.size >= 2 }.map { gf.createLineString(it) }
        return when (ls.size) { 0 -> null; 1 -> ls[0]; else -> gf.createMultiLineString(ls.toTypedArray()) }
    }

    /** الحلقات باتجاه عقارب الساعة خارجية، والعكس فتحات (قاعدة Shapefile) */
    private fun polygons(parts: List<Array<Coordinate>>): Geometry? {
        val rings = parts.mapNotNull { a ->
            var c = a
            if (c.size >= 3 && !c.first().equals2D(c.last())) c += c.first()
            if (c.size < 4) null else gf.createLinearRing(c)
        }
        val shells = ArrayList<LinearRing>()
        val holes = ArrayList<LinearRing>()
        for (r in rings) if (Orientation.isCCW(r.coordinates)) holes.add(r) else shells.add(r)
        if (shells.isEmpty()) { shells.addAll(holes); holes.clear() }
        val assigned = shells.map { ArrayList<LinearRing>() }.toMutableList()
        for (h in holes) {
            val p = h.getCoordinateN(0)
            var idx = shells.indexOfFirst { it.envelopeInternal.contains(h.envelopeInternal) && PointLocation.isInRing(p, it.coordinates) }
            if (idx < 0) { shells.add(h); assigned.add(ArrayList()); idx = -1 }
            if (idx >= 0) assigned[idx].add(h)
        }
        val polys = shells.mapIndexed { i, s -> gf.createPolygon(s, assigned[i].toTypedArray()) }
        return when (polys.size) { 0 -> null; 1 -> polys[0]; else -> gf.createMultiPolygon(polys.toTypedArray()) }
    }

    // ---------- DBF ----------
    class Dbf(val names: List<String>, val rows: List<Map<String, Any?>>, val dateFields: Set<String>)

    private fun strictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) { null }

    fun charsetFromCpg(cpg: String?): Charset? {
        val t = cpg?.trim()?.uppercase() ?: return null
        return when {
            t.isEmpty() -> null
            t.contains("UTF") -> Charsets.UTF_8
            t == "1256" || t.contains("1256") -> charset("windows-1256")
            t == "1252" -> charset("windows-1252")
            else -> try { Charset.forName(t) } catch (e: Exception) { null }
        }
    }

    fun parseDbf(b: ByteArray, cpg: String?): Dbf {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.getInt(4)
        val hl = bb.getShort(8).toInt() and 0xFFFF
        val rl = bb.getShort(10).toInt() and 0xFFFF
        val forced = charsetFromCpg(cpg)
        fun dec(bytes: ByteArray): String = (forced?.let { String(bytes, it) } ?: strictUtf8(bytes) ?: String(bytes, charset("windows-1256"))).trim { it <= ' ' || it == '\u0000' }
        class F(val name: String, val type: Char, val len: Int, val dec: Int)
        val fields = ArrayList<F>()
        var p = 32
        while (p + 32 <= hl && b[p] != 0x0D.toByte()) {
            val name = dec(b.copyOfRange(p, p + 11).takeWhile { it != 0.toByte() }.toByteArray())
            fields.add(F(name, (b[p + 11].toInt() and 0xFF).toChar(), b[p + 16].toInt() and 0xFF, b[p + 17].toInt() and 0xFF))
            p += 32
        }
        val names = LayerBuilder.uniqueNames(fields.map { it.name })
        val dates = HashSet<String>()
        val rows = ArrayList<Map<String, Any?>>()
        for (i in 0 until n) {
            val rs = hl + i * rl
            if (rs + rl > b.size) break
            val deleted = b[rs] == 0x2A.toByte()
            var off = rs + 1
            val m = LinkedHashMap<String, Any?>()
            fields.forEachIndexed { k, f ->
                val raw = b.copyOfRange(off, off + f.len)
                off += f.len
                val s = dec(raw)
                m[names[k]] = when (f.type) {
                    'N', 'F' -> if (s.isEmpty() || s.all { it == '*' }) null else if (f.dec > 0 || s.contains('.')) s.toDoubleOrNull() else s.toLongOrNull() ?: s.toDoubleOrNull()
                    'D' -> if (s.length == 8) { dates.add(names[k]); "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}" } else null
                    'L' -> when (s.firstOrNull()?.uppercaseChar()) { 'T', 'Y' -> true; 'F', 'N' -> false; else -> null }
                    else -> s.ifEmpty { null }
                }
            }
            if (!deleted) rows.add(m) else rows.add(DELETED)
        }
        return Dbf(names, rows, dates)
    }

    private val DELETED: Map<String, Any?> = mapOf("\u0000deleted" to true)

    /** [files]: امتداد صغير → محتوى الملف */
    fun read(baseName: String, files: Map<String, ByteArray>): ParsedLayer {
        val shp = files["shp"] ?: throw IllegalArgumentException("ملف .shp مفقود")
        val res = parseShp(shp)
        val warnings = ArrayList(res.warnings)
        val dbf = files["dbf"]?.let { parseDbf(it, files["cpg"]?.let { c -> String(c) }) }
        if (dbf == null) warnings.add("ملف .dbf مفقود — لا جدول خصائص")
        var geoms = res.geoms
        var rows: List<Map<String, Any?>> = dbf?.rows ?: emptyList()
        if (dbf != null && rows.size != geoms.size) {
            warnings.add("عدد السجلات (${rows.size}) لا يطابق عدد الأشكال (${geoms.size})")
            val n = minOf(rows.size, geoms.size); geoms = geoms.take(n); rows = rows.take(n)
        }
        val raw = ArrayList<RawFeature>()
        geoms.forEachIndexed { i, g ->
            val r = rows.getOrNull(i)
            if (r !== DELETED) raw.add(RawFeature(g, r ?: emptyMap()))
        }
        val crs = files["prj"]?.let { Crs.detectFromPrj(String(it)) }
        if (files["prj"] == null) warnings.add("لا يوجد ملف .prj — يجب اختيار نظام الإحداثيات يدوياً")
        else if (crs == null) warnings.add("نظام الإحداثيات في .prj غير معروف للتطبيق — اختره يدوياً")
        val layers = LayerBuilder.build(baseName, "Shapefile", crs, raw, warnings)
        // ملف Shapefile يحوي نوعاً واحداً؛ إذا خرج أكثر من طبقة نعيد الأولى ونحذر
        return layers.firstOrNull() ?: throw IllegalArgumentException("لا توجد معالم في الملف")
    }
}
