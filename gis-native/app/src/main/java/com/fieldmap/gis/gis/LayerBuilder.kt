package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.Feature
import com.fieldmap.gis.domain.FieldDef
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.domain.ParsedLayer
import org.locationtech.jts.geom.Geometry

/** معلم خام قبل تحديد أنواع الحقول وتقسيم الأنواع الهندسية */
class RawFeature(val geom: Geometry?, val attrs: Map<String, Any?>)

object LayerBuilder {
    /** يستنتج أنواع الحقول من القيم ويحول القيم إلى النوع المستنتج */
    fun inferFields(rows: List<Map<String, Any?>>, forced: Map<String, FieldType> = emptyMap()): Pair<List<FieldDef>, List<Map<String, Any?>>> {
        val keys = LinkedHashSet<String>()
        rows.forEach { keys.addAll(it.keys) }
        val fields = keys.map { k ->
            val vals = rows.mapNotNull { it[k] }
            val t = forced[k] ?: when {
                vals.isEmpty() -> FieldType.TEXT
                vals.all { it is Boolean } -> FieldType.BOOL
                vals.all { it is Long || it is Int || it is Short || it is Byte } -> FieldType.INTEGER
                vals.all { it is Number } -> FieldType.REAL
                else -> FieldType.TEXT
            }
            FieldDef(k, t)
        }
        val out = rows.map { r ->
            val m = LinkedHashMap<String, Any?>()
            for (f in fields) {
                val v = r[f.name]
                m[f.name] = if (v == null) null else when (f.type) {
                    FieldType.INTEGER -> (v as? Number)?.toLong() ?: v.toString().toLongOrNull()
                    FieldType.REAL -> (v as? Number)?.toDouble() ?: v.toString().toDoubleOrNull()
                    FieldType.BOOL -> v as? Boolean ?: (v.toString().lowercase() in setOf("1", "true", "نعم"))
                    else -> v.toString()
                }
            }
            m
        }
        return fields to out
    }

    /** يقسّم المعالم حسب النوع الهندسي، فيخرج من الملف المختلط عدة طبقات */
    fun build(baseName: String, source: String, crs: Crs.Def?, raw: List<RawFeature>, warnings: List<String> = emptyList()): List<ParsedLayer> {
        val groups = LinkedHashMap<GeomKind, MutableList<RawFeature>>()
        for (r in raw) {
            val g = r.geom
            if (g == null || g.isEmpty) {
                groups.getOrPut(GeomKind.NONE) { ArrayList() }.add(RawFeature(null, r.attrs))
                continue
            }
            for (part in Geo.flatten(g)) {
                val k = Geo.kindOf(part) ?: continue
                groups.getOrPut(k) { ArrayList() }.add(RawFeature(part, r.attrs))
            }
        }
        val many = groups.size > 1
        return groups.map { (kind, list) ->
            val (fields, rows) = inferFields(list.map { it.attrs })
            val feats = list.mapIndexed { i, r -> Feature(i + 1L, r.geom, rows[i]) }
            val w = ArrayList(warnings)
            if (kind != GeomKind.NONE) {
                val bad = feats.count { it.geom?.isValid == false }
                if (bad > 0) w.add("$bad معلماً بهندسة غير صالحة (تقاطع ذاتي أو حلقة غير مغلقة) — سُتحفظ كما هي")
            }
            ParsedLayer(if (many) "$baseName (${kind.ar})" else baseName, kind, fields, feats, crs, source, w)
        }
    }

    /** أسماء حقول فريدة وآمنة لـ SQLite وGeoPackage */
    fun uniqueNames(names: List<String>): List<String> {
        val used = HashSet<String>()
        return names.map { raw ->
            var n = raw.replace(Regex("[\\u0000-\\u001F\"]"), "").trim().ifEmpty { "field" }
            if (n.equals("fid", true) || n.equals("geom", true)) n += "_"
            var cand = n
            var i = 2
            while (!used.add(cand.lowercase())) cand = "${n}_${i++}"
            cand
        }
    }
}
