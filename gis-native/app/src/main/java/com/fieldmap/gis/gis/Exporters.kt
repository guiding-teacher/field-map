package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.Feature
import com.fieldmap.gis.domain.FieldDef
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.domain.GeomKind
import org.locationtech.jts.algorithm.Orientation
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.MultiPoint
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.io.WKTWriter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** كاتب Shapefile كامل: .shp .shx .dbf .prj .cpg (UTF-8) */
object ShapefileWriter {
    private const val GEOG = "GEOGCS[\"GCS_WGS_1984\",DATUM[\"D_WGS_1984\",SPHEROID[\"WGS_1984\",6378137.0,298.257223563]],PRIMEM[\"Greenwich\",0.0],UNIT[\"Degree\",0.0174532925199433]]"

    fun prj(crs: Crs.Def): String = when {
        crs.epsg == 4326 -> GEOG
        crs.epsg == 3857 -> "PROJCS[\"WGS_1984_Web_Mercator_Auxiliary_Sphere\",$GEOG,PROJECTION[\"Mercator_Auxiliary_Sphere\"],PARAMETER[\"False_Easting\",0.0],PARAMETER[\"False_Northing\",0.0],PARAMETER[\"Central_Meridian\",0.0],PARAMETER[\"Standard_Parallel_1\",0.0],PARAMETER[\"Auxiliary_Sphere_Type\",0.0],UNIT[\"Meter\",1.0]]"
        crs.epsg in 32601..32660 || crs.epsg in 32701..32760 -> {
            val south = crs.epsg >= 32700
            val z = crs.epsg % 100
            "PROJCS[\"WGS_1984_UTM_Zone_$z${if (south) "S" else "N"}\",$GEOG,PROJECTION[\"Transverse_Mercator\"],PARAMETER[\"False_Easting\",500000.0],PARAMETER[\"False_Northing\",${if (south) "10000000.0" else "0.0"}],PARAMETER[\"Central_Meridian\",${z * 6 - 183}.0],PARAMETER[\"Scale_Factor\",0.9996],PARAMETER[\"Latitude_Of_Origin\",0.0],UNIT[\"Meter\",1.0]]"
        }
        else -> GEOG
    }

    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    private fun ringBytes(c: Array<Coordinate>, shell: Boolean): Array<Coordinate> {
        // قاعدة Shapefile: الخارجية باتجاه عقارب الساعة والفتحات عكسها
        val ccw = Orientation.isCCW(c)
        return if (ccw == shell) c.reversedArray() else c
    }

    private class Rec(val bytes: ByteArray, val box: DoubleArray?)

    private fun record(kind: GeomKind, multiPts: Boolean, g: Geometry?): Rec {
        if (g == null || g.isEmpty) return Rec(le(4).putInt(0).array(), null)
        val e = g.envelopeInternal
        val box = doubleArrayOf(e.minX, e.minY, e.maxX, e.maxY)
        when (kind) {
            GeomKind.POINT -> {
                if (!multiPts) { val p = g.coordinate; return Rec(le(20).putInt(1).putDouble(p.x).putDouble(p.y).array(), box) }
                val cs = g.coordinates
                val bb = le(40 + 16 * cs.size).putInt(8)
                box.forEach { bb.putDouble(it) }; bb.putInt(cs.size); cs.forEach { bb.putDouble(it.x); bb.putDouble(it.y) }
                return Rec(bb.array(), box)
            }
            else -> {
                val parts = ArrayList<Array<Coordinate>>()
                if (kind == GeomKind.LINE) for (i in 0 until g.numGeometries) parts.add((g.getGeometryN(i) as LineString).coordinates)
                else for (i in 0 until g.numGeometries) {
                    val p = g.getGeometryN(i) as Polygon
                    parts.add(ringBytes(p.exteriorRing.coordinates, true))
                    for (k in 0 until p.numInteriorRing) parts.add(ringBytes(p.getInteriorRingN(k).coordinates, false))
                }
                val n = parts.sumOf { it.size }
                val bb = le(44 + 4 * parts.size + 16 * n).putInt(if (kind == GeomKind.LINE) 3 else 5)
                box.forEach { bb.putDouble(it) }; bb.putInt(parts.size); bb.putInt(n)
                var off = 0; parts.forEach { bb.putInt(off); off += it.size }
                parts.forEach { a -> a.forEach { bb.putDouble(it.x); bb.putDouble(it.y) } }
                return Rec(bb.array(), box)
            }
        }
    }

    private fun trunc(s: String, maxBytes: Int): ByteArray {
        var t = s
        while (t.toByteArray().size > maxBytes) t = t.dropLast(1)
        return t.toByteArray()
    }

    fun shortNames(names: List<String>): List<String> {
        val used = HashSet<String>()
        return names.map { n ->
            var base = n
            while (base.toByteArray().size > 10) base = base.dropLast(1)
            var cand = base; var i = 1
            while (!used.add(cand.lowercase())) { val suf = "_${i++}"; var b = base; while ((b + suf).toByteArray().size > 10) b = b.dropLast(1); cand = b + suf }
            cand
        }
    }

    fun dbf(fields: List<FieldDef>, rows: List<Map<String, Any?>>): ByteArray {
        val names = shortNames(fields.map { it.name })
        val lens = fields.map { f -> when (f.type) {
            FieldType.TEXT -> rows.maxOfOrNull { (it[f.name]?.toString() ?: "").toByteArray().size }?.coerceIn(1, 254) ?: 1
            FieldType.INTEGER -> 18; FieldType.REAL -> 20; FieldType.DATE -> 8; FieldType.BOOL -> 1 } }
        val hl = 33 + 32 * fields.size
        val rl = 1 + lens.sum()
        val bb = le(hl + rl * rows.size + 1)
        val cal = Calendar.getInstance()
        bb.put(0, 3); bb.put(1, (cal.get(Calendar.YEAR) - 1900).toByte()); bb.put(2, (cal.get(Calendar.MONTH) + 1).toByte()); bb.put(3, cal.get(Calendar.DAY_OF_MONTH).toByte())
        bb.putInt(4, rows.size); bb.putShort(8, hl.toShort()); bb.putShort(10, rl.toShort()); bb.put(29, 0x57)
        fields.forEachIndexed { i, f ->
            val p = 32 + 32 * i
            names[i].toByteArray().forEachIndexed { k, b -> bb.put(p + k, b) }
            bb.put(p + 11, when (f.type) { FieldType.TEXT -> 'C'; FieldType.INTEGER, FieldType.REAL -> 'N'; FieldType.DATE -> 'D'; FieldType.BOOL -> 'L' }.code.toByte())
            bb.put(p + 16, lens[i].toByte()); bb.put(p + 17, (if (f.type == FieldType.REAL) 8 else 0).toByte())
        }
        bb.put(hl - 1, 0x0D)
        var p = hl
        for (r in rows) {
            bb.put(p++, 0x20)
            fields.forEachIndexed { i, f ->
                val len = lens[i]
                val v = r[f.name]
                val raw: ByteArray = when {
                    v == null -> ByteArray(0)
                    f.type == FieldType.TEXT -> trunc(v.toString(), len)
                    f.type == FieldType.INTEGER -> v.toString().substringBefore('.').toByteArray()
                    f.type == FieldType.REAL -> (v as? Number)?.let { String.format(Locale.US, "%.8f", it.toDouble()) }?.toByteArray() ?: ByteArray(0)
                    f.type == FieldType.DATE -> v.toString().replace("-", "").take(8).toByteArray()
                    else -> byteArrayOf((if (v == true) 'T' else 'F').code.toByte())
                }
                val right = f.type == FieldType.INTEGER || f.type == FieldType.REAL
                val bytes = if (raw.size > len) raw.copyOf(len) else raw
                val pad = len - bytes.size
                if (right) { for (k in 0 until pad) bb.put(p + k, 0x20); for (k in bytes.indices) bb.put(p + pad + k, bytes[k]) }
                else { for (k in bytes.indices) bb.put(p + k, bytes[k]); for (k in bytes.size until len) bb.put(p + k, 0x20) }
                p += len
            }
        }
        bb.put(p, 0x1A)
        return bb.array()
    }

    /** يعيد ملفات الـ Shapefile (الامتداد → المحتوى) بإحداثيات [crs] (يجب أن تكون الهندسات محولة مسبقاً) */
    fun write(kind: GeomKind, fields: List<FieldDef>, feats: List<Feature>, crs: Crs.Def): Map<String, ByteArray> {
        require(kind != GeomKind.NONE) { "لا يمكن كتابة Shapefile لجدول بلا هندسة" }
        val multiPts = kind == GeomKind.POINT && feats.any { (it.geom?.numGeometries ?: 0) > 1 }
        val recs = feats.map { record(kind, multiPts, it.geom) }
        val type = when (kind) { GeomKind.POINT -> if (multiPts) 8 else 1; GeomKind.LINE -> 3; else -> 5 }
        val boxes = recs.mapNotNull { it.box }
        val bx = doubleArrayOf(boxes.minOfOrNull { it[0] } ?: 0.0, boxes.minOfOrNull { it[1] } ?: 0.0, boxes.maxOfOrNull { it[2] } ?: 0.0, boxes.maxOfOrNull { it[3] } ?: 0.0)
        fun header(bb: ByteBuffer, words: Int) {
            bb.order(ByteOrder.BIG_ENDIAN); bb.putInt(0, 9994); bb.putInt(24, words)
            bb.order(ByteOrder.LITTLE_ENDIAN); bb.putInt(28, 1000); bb.putInt(32, type)
            for (i in 0..3) bb.putDouble(36 + 8 * i, bx[i])
        }
        val shpLen = 100 + recs.sumOf { 8 + it.bytes.size }
        val shp = ByteBuffer.allocate(shpLen); header(shp, shpLen / 2)
        val shx = ByteBuffer.allocate(100 + 8 * recs.size); header(shx, shx.capacity() / 2)
        shp.position(100); shx.position(100)
        recs.forEachIndexed { i, r ->
            shx.order(ByteOrder.BIG_ENDIAN); shx.putInt(shp.position() / 2); shx.putInt(r.bytes.size / 2)
            shp.order(ByteOrder.BIG_ENDIAN); shp.putInt(i + 1); shp.putInt(r.bytes.size / 2); shp.put(r.bytes)
        }
        return mapOf("shp" to shp.array(), "shx" to shx.array(), "dbf" to dbf(fields, feats.map { it.attrs }),
            "prj" to prj(crs).toByteArray(), "cpg" to "UTF-8".toByteArray())
    }

    fun zip(baseName: String, files: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> files.forEach { (ext, b) -> z.putNextEntry(ZipEntry("$baseName.$ext")); z.write(b); z.closeEntry() } }
        return bos.toByteArray()
    }
}

object TextExporters {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** CSV بـ UTF-8 مع BOM ليفتح العربية صحيحاً في Excel */
    fun csv(kind: GeomKind, fields: List<FieldDef>, feats: List<Feature>): ByteArray {
        fun cell(v: Any?): String { val s = v?.toString() ?: ""; return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s }
        val sb = StringBuilder("\uFEFF")
        val geomCols = when (kind) { GeomKind.POINT -> listOf("lat", "lon"); GeomKind.NONE -> emptyList(); else -> listOf("wkt") }
        sb.append((fields.map { it.name } + geomCols).joinToString(",") { cell(it) }).append("\r\n")
        val w = WKTWriter()
        for (f in feats) {
            val g = f.geom
            val gc: List<String> = when (kind) {
                GeomKind.POINT -> if (g != null && !g.isEmpty) { val c = g.coordinate; listOf(c.y.toString(), c.x.toString()) } else listOf("", "")
                GeomKind.NONE -> emptyList()
                else -> listOf(if (g == null || g.isEmpty) "" else w.write(g))
            }
            sb.append((fields.map { cell(f.attrs[it.name]) } + gc.map { cell(it) }).joinToString(",")).append("\r\n")
        }
        return sb.toString().toByteArray()
    }

    private fun coords(a: Array<Coordinate>) = a.joinToString(" ") { "${it.x},${it.y},0" }

    private fun kmlGeom(g: Geometry): String = when (g) {
        is Point -> "<Point><coordinates>${g.x},${g.y},0</coordinates></Point>"
        is LineString -> "<LineString><coordinates>${coords(g.coordinates)}</coordinates></LineString>"
        is Polygon -> "<Polygon><outerBoundaryIs><LinearRing><coordinates>${coords(g.exteriorRing.coordinates)}</coordinates></LinearRing></outerBoundaryIs>" +
            (0 until g.numInteriorRing).joinToString("") { "<innerBoundaryIs><LinearRing><coordinates>${coords(g.getInteriorRingN(it).coordinates)}</coordinates></LinearRing></innerBoundaryIs>" } + "</Polygon>"
        else -> "<MultiGeometry>" + (0 until g.numGeometries).joinToString("") { kmlGeom(g.getGeometryN(it)) } + "</MultiGeometry>"
    }

    fun kml(layerName: String, fields: List<FieldDef>, feats: List<Feature>): ByteArray {
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>${esc(layerName)}</name>\n")
        val nameField = fields.firstOrNull { it.type == FieldType.TEXT }?.name
        feats.forEachIndexed { i, f ->
            val g = f.geom ?: return@forEachIndexed
            sb.append("<Placemark><name>${esc(nameField?.let { f.attrs[it]?.toString() } ?: "${i + 1}")}</name><ExtendedData>")
            fields.forEach { fd -> f.attrs[fd.name]?.let { sb.append("<Data name=\"${esc(fd.name)}\"><value>${esc(it.toString())}</value></Data>") } }
            sb.append("</ExtendedData>").append(kmlGeom(g)).append("</Placemark>\n")
        }
        sb.append("</Document></kml>")
        return sb.toString().toByteArray()
    }
}
