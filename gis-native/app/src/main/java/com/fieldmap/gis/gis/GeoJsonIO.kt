package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.Feature
import com.fieldmap.gis.domain.FieldDef
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.domain.ParsedLayer
import org.json.JSONArray
import org.json.JSONObject
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.MultiLineString
import org.locationtech.jts.geom.MultiPoint
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon

object GeoJsonIO {
    private val gf = GeometryFactory()

    private fun c(a: JSONArray) = Coordinate(a.getDouble(0), a.getDouble(1))
    private fun cs(a: JSONArray) = Array(a.length()) { c(a.getJSONArray(it)) }
    private fun polygon(a: JSONArray): Polygon {
        val shell = gf.createLinearRing(close(cs(a.getJSONArray(0))))
        val holes = Array(a.length() - 1) { gf.createLinearRing(close(cs(a.getJSONArray(it + 1)))) }
        return gf.createPolygon(shell, holes)
    }
    private fun close(a: Array<Coordinate>) = if (a.isNotEmpty() && !a.first().equals2D(a.last())) a + a.first() else a

    fun geometry(o: JSONObject): Geometry? {
        if (o.isNull("type")) return null
        return when (o.getString("type")) {
            "Point" -> gf.createPoint(c(o.getJSONArray("coordinates")))
            "MultiPoint" -> gf.createMultiPointFromCoords(cs(o.getJSONArray("coordinates")))
            "LineString" -> gf.createLineString(cs(o.getJSONArray("coordinates")))
            "MultiLineString" -> o.getJSONArray("coordinates").let { a -> gf.createMultiLineString(Array(a.length()) { gf.createLineString(cs(a.getJSONArray(it))) }) }
            "Polygon" -> polygon(o.getJSONArray("coordinates"))
            "MultiPolygon" -> o.getJSONArray("coordinates").let { a -> gf.createMultiPolygon(Array(a.length()) { polygon(a.getJSONArray(it)) }) }
            "GeometryCollection" -> o.getJSONArray("geometries").let { a ->
                gf.createGeometryCollection(Array(a.length()) { geometry(a.getJSONObject(it)) ?: gf.createPoint() })
            }
            else -> null
        }
    }

    private fun value(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is Int -> v.toLong()
        is Long, is Double, is Boolean, is String -> v
        is Number -> v.toDouble()
        else -> v.toString() // كائن أو مصفوفة متداخلة تحفظ كنص JSON
    }

    /** يقرأ GeoJSON (FeatureCollection أو Feature أو Geometry) */
    fun parse(text: String, baseName: String): List<ParsedLayer> {
        val root = JSONObject(text.trim().removePrefix("﻿"))
        val warnings = ArrayList<String>()
        val feats = ArrayList<JSONObject>()
        when (root.optString("type")) {
            "FeatureCollection" -> root.getJSONArray("features").let { a -> for (i in 0 until a.length()) feats.add(a.getJSONObject(i)) }
            "Feature" -> feats.add(root)
            else -> feats.add(JSONObject().put("type", "Feature").put("geometry", root).put("properties", JSONObject()))
        }
        var crs: Crs.Def? = Crs.WGS84
        root.optJSONObject("crs")?.optJSONObject("properties")?.optString("name")?.let { name ->
            val code = Regex("(?:EPSG[:]{1,2}|CRS84)(\\d*)").find(name)?.groupValues?.get(1)?.toIntOrNull()
            crs = if (name.contains("CRS84", true)) Crs.WGS84 else code?.let { Crs.byEpsg(it) }
        }
        val raw = ArrayList<RawFeature>()
        var skipped = 0
        for (f in feats) {
            try {
                val g = f.optJSONObject("geometry")?.let { geometry(it) }
                val props = LinkedHashMap<String, Any?>()
                f.optJSONObject("properties")?.let { p -> for (k in p.keys()) props[k] = value(p.get(k)) }
                raw.add(RawFeature(g, props))
            } catch (e: Exception) { skipped++ }
        }
        if (skipped > 0) warnings.add("تخطي $skipped معلماً بهندسة تالفة")
        return LayerBuilder.build(baseName, "GeoJSON", crs, raw, warnings)
    }

    // ---------- الكتابة ----------
    private fun num(sb: StringBuilder, d: Double) { if (d.isNaN() || d.isInfinite()) sb.append("null") else sb.append(d) }
    private fun pos(sb: StringBuilder, c: Coordinate) { sb.append('['); num(sb, c.x); sb.append(','); num(sb, c.y); sb.append(']') }
    private fun posList(sb: StringBuilder, a: Array<Coordinate>) {
        sb.append('[')
        a.forEachIndexed { i, c -> if (i > 0) sb.append(','); pos(sb, c) }
        sb.append(']')
    }
    private fun polyCoords(sb: StringBuilder, p: Polygon) {
        sb.append('[')
        posList(sb, p.exteriorRing.coordinates)
        for (i in 0 until p.numInteriorRing) { sb.append(','); posList(sb, p.getInteriorRingN(i).coordinates) }
        sb.append(']')
    }

    fun writeGeometry(sb: StringBuilder, g: Geometry) {
        when (g) {
            is Point -> { sb.append("{\"type\":\"Point\",\"coordinates\":"); pos(sb, g.coordinate); sb.append('}') }
            is MultiPoint -> { sb.append("{\"type\":\"MultiPoint\",\"coordinates\":"); posList(sb, g.coordinates); sb.append('}') }
            is LineString -> { sb.append("{\"type\":\"LineString\",\"coordinates\":"); posList(sb, g.coordinates); sb.append('}') }
            is MultiLineString -> {
                sb.append("{\"type\":\"MultiLineString\",\"coordinates\":[")
                for (i in 0 until g.numGeometries) { if (i > 0) sb.append(','); posList(sb, g.getGeometryN(i).coordinates) }
                sb.append("]}")
            }
            is Polygon -> { sb.append("{\"type\":\"Polygon\",\"coordinates\":"); polyCoords(sb, g); sb.append('}') }
            is MultiPolygon -> {
                sb.append("{\"type\":\"MultiPolygon\",\"coordinates\":[")
                for (i in 0 until g.numGeometries) { if (i > 0) sb.append(','); polyCoords(sb, g.getGeometryN(i) as Polygon) }
                sb.append("]}")
            }
            else -> sb.append("null")
        }
    }

    /** FeatureCollection؛ [withId] يضيف الخاصية _fid لاستعلام المعالم من الخريطة */
    fun write(features: List<Feature>, fields: List<FieldDef>, withId: Boolean = true): String {
        val sb = StringBuilder(features.size * 120 + 64)
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true
        for (f in features) {
            val g = f.geom ?: continue
            if (!first) sb.append(',')
            first = false
            sb.append("{\"type\":\"Feature\",\"geometry\":")
            writeGeometry(sb, g)
            sb.append(",\"properties\":{")
            var any = false
            if (withId) { sb.append("\"_fid\":").append(f.id); any = true }
            for (fd in fields) {
                val v = f.attrs[fd.name] ?: continue
                if (any) sb.append(',')
                any = true
                sb.append(JSONObject.quote(fd.name)).append(':')
                when {
                    v is Double && (v.isNaN() || v.isInfinite()) -> sb.append("null")
                    v is Number || v is Boolean -> sb.append(v)
                    else -> sb.append(JSONObject.quote(v.toString()))
                }
            }
            sb.append("}}")
        }
        sb.append("]}")
        return sb.toString()
    }
}
