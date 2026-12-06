package com.fieldmap.gis.gis

import com.fieldmap.gis.data.GpkgImport
import com.fieldmap.gis.domain.ParsedLayer
import java.io.File
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class SourceFile(val name: String, val bytes: ByteArray)

class ImportOutcome(val layers: List<ParsedLayer>, val errors: List<String>)

/** يحول ملفات المستخدم إلى طبقات مقروءة. لا يدّعي دعم صيغة لم تنفذ فعلاً */
object Importer {
    private val UNSUPPORTED = mapOf(
        "xls" to "XLS غير مدعوم — صدّره إلى CSV",
        "gdb" to "File Geodatabase غير مدعوم مباشرة (ترخيص ESRI) — حوّله إلى GeoPackage أو Shapefile",
        "tif" to "Raster/GeoTIFF مجدول للمرحلة E", "tiff" to "Raster/GeoTIFF مجدول للمرحلة E",
        "dxf" to "استيراد DXF لم ينفذ بعد — حوّله إلى Shapefile أو GeoJSON",
    )

    private fun ext(n: String) = n.substringAfterLast('.', "").lowercase()
    private fun base(n: String) = n.substringBeforeLast('.')
    private fun leaf(n: String) = n.substringAfterLast('/')

    /** يفك ملفات ZIP وKMZ (إلى kml) ويعيد قائمة مسطحة */
    fun expand(files: List<SourceFile>): List<SourceFile> {
        val out = ArrayList<SourceFile>()
        for (f in files) {
            val e = ext(f.name)
            if (e == "zip" || e == "kmz") {
                ZipInputStream(ByteArrayInputStream(f.bytes)).use { z ->
                    while (true) {
                        val en = z.nextEntry ?: break
                        if (en.isDirectory || en.name.contains("__MACOSX")) continue
                        out.add(SourceFile(if (e == "kmz") base(f.name) + "." + ext(en.name) else en.name, z.readBytes()))
                    }
                }
            } else out.add(f)
        }
        return out
    }

    fun parse(input: List<SourceFile>, cacheDir: File? = null): ImportOutcome {
        val layers = ArrayList<ParsedLayer>()
        val errors = ArrayList<String>()
        val files = try { expand(input) } catch (e: Exception) { errors.add("تعذر فك الضغط: ${e.message}"); input }
        // مجموعات Shapefile حسب المسار الأساسي
        val shp = files.filter { ext(it.name) in setOf("shp", "dbf", "prj", "cpg", "shx") }.groupBy { base(it.name).lowercase() }
        for ((k, grp) in shp) {
            if (grp.none { ext(it.name) == "shp" }) { errors.add("${leaf(k)}: ملف .shp مفقود"); continue }
            try { layers.add(ShapefileIO.read(leaf(grp.first { ext(it.name) == "shp" }.name).let { base(it) }, grp.associate { ext(it.name) to it.bytes })) }
            catch (e: Exception) { errors.add("${leaf(k)}: ${e.message}") }
        }
        for (f in files) {
            val e = ext(f.name)
            val b = leaf(base(f.name))
            try {
                when (e) {
                    "geojson", "json" -> layers += GeoJsonIO.parse(String(f.bytes, Charsets.UTF_8), b)
                    "kml" -> layers += KmlIO.parse(f.bytes, b)
                    "gpx" -> layers += GpxIO.parse(f.bytes, b)
                    "xlsx" -> layers += XlsxIO.parse(f.bytes, b)
                    "gpkg" -> layers += GpkgImport.read(f.bytes, b, cacheDir ?: throw IllegalArgumentException("مجلد مؤقت غير متاح"))
                    "csv", "txt", "tsv" -> layers += CsvIO.parse(f.bytes, b)
                    "shp", "dbf", "prj", "cpg", "shx", "zip", "kmz" -> {}
                    else -> errors.add("${leaf(f.name)}: " + (UNSUPPORTED[e] ?: "صيغة غير مدعومة (.$e)"))
                }
            } catch (ex: Exception) { errors.add("${leaf(f.name)}: ${ex.message ?: ex.javaClass.simpleName}") }
        }
        return ImportOutcome(layers, errors)
    }

    /** يحول الطبقة إلى WGS84؛ يرمي استثناء إذا خرجت النتائج عن المدى المنطقي (نظام خاطئ) */
    fun toWgs84(p: ParsedLayer, crs: Crs.Def): ParsedLayer {
        if (crs.epsg == 4326) return p
        val feats = p.features.map { f ->
            val g = f.geom?.let { Crs.reproject(it, crs, Crs.WGS84) }
            com.fieldmap.gis.domain.Feature(f.id, g, f.attrs)
        }
        val bad = feats.count { f -> f.geom?.envelopeInternal?.let { it.minY < -90 || it.maxY > 90 || it.minX < -180 || it.maxX > 180 || it.isNull } == true }
        if (bad > 0) throw IllegalArgumentException("نظام الإحداثيات المختار لا يناسب البيانات ($bad معلماً خارج المدى). اختر نظاماً آخر")
        return ParsedLayer(p.name, p.kind, p.fields, feats, Crs.WGS84, "${p.source} — أصله EPSG:${crs.epsg}", p.warnings)
    }
}
