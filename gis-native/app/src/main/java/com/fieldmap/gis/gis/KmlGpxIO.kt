package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.ParsedLayer
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory

object KmlIO {
    private val gf = GeometryFactory()

    /** "lon,lat[,alt]" مفصولة بمسافات */
    private fun coords(text: String): Array<Coordinate> =
        text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.map {
            val p = it.split(',')
            Coordinate(p[0].toDouble(), p[1].toDouble())
        }.toTypedArray()

    private fun ring(n: XNode?): org.locationtech.jts.geom.LinearRing? {
        val t = n?.deep("coordinates")?.firstOrNull()?.txt() ?: return null
        var a = coords(t)
        if (a.isNotEmpty() && !a.first().equals2D(a.last())) a += a.first()
        return gf.createLinearRing(a)
    }

    private fun geom(n: XNode): Geometry? = when (n.name) {
        "Point" -> n.child("coordinates")?.txt()?.let { gf.createPoint(coords(it).first()) }
        "LineString", "LinearRing" -> n.child("coordinates")?.txt()?.let { gf.createLineString(coords(it)) }
        "Polygon" -> {
            val shell = ring(n.child("outerBoundaryIs"))
            if (shell == null) null else gf.createPolygon(shell, n.children("innerBoundaryIs").mapNotNull { ring(it) }.toTypedArray())
        }
        "MultiGeometry" -> {
            val parts = n.kids.mapNotNull { geom(it) }
            if (parts.isEmpty()) null else gf.createGeometryCollection(parts.toTypedArray())
        }
        else -> null
    }

    fun parse(bytes: ByteArray, baseName: String): List<ParsedLayer> {
        val root = XmlDom.parse(bytes)
        val raw = ArrayList<RawFeature>()
        var skipped = 0
        fun walk(n: XNode, folder: String?) {
            for (k in n.kids) {
                when (k.name) {
                    "Folder", "Document" -> walk(k, k.childText("name") ?: folder)
                    "Placemark" -> try {
                        val props = LinkedHashMap<String, Any?>()
                        props["name"] = k.childText("name")
                        k.childText("description")?.let { props["description"] = it }
                        if (folder != null) props["folder"] = folder
                        k.deep("Data").forEach { d -> props[d.attrs["name"] ?: "data"] = d.childText("value") }
                        k.deep("SimpleData").forEach { d -> props[d.attrs["name"] ?: "data"] = d.txt() }
                        val g = k.kids.firstNotNullOfOrNull { c -> geom(c) }
                        raw.add(RawFeature(g, props))
                    } catch (e: Exception) { skipped++ }
                    else -> {}
                }
            }
        }
        walk(root, null)
        val w = if (skipped > 0) listOf("تخطي $skipped علامة بإحداثيات تالفة") else emptyList()
        return LayerBuilder.build(baseName, "KML", Crs.WGS84, raw, w)
    }
}

object GpxIO {
    private val gf = GeometryFactory()

    private fun pt(n: XNode) = Coordinate(n.attrs["lon"]!!.toDouble(), n.attrs["lat"]!!.toDouble())

    fun parse(bytes: ByteArray, baseName: String): List<ParsedLayer> {
        val root = XmlDom.parse(bytes)
        val out = ArrayList<ParsedLayer>()
        var skipped = 0
        val wpts = ArrayList<RawFeature>()
        for (w in root.children("wpt")) try {
            wpts.add(RawFeature(gf.createPoint(pt(w)), linkedMapOf(
                "name" to w.childText("name"), "ele" to w.childText("ele")?.toDoubleOrNull(),
                "time" to w.childText("time"), "desc" to w.childText("desc"))))
        } catch (e: Exception) { skipped++ }
        val lines = ArrayList<RawFeature>()
        for (t in root.children("trk")) try {
            val segs = t.children("trkseg").map { s -> gf.createLineString(s.children("trkpt").map { pt(it) }.toTypedArray()) }.filter { it.numPoints >= 2 }
            if (segs.isNotEmpty()) lines.add(RawFeature(gf.createMultiLineString(segs.toTypedArray()), linkedMapOf("name" to t.childText("name"), "type" to "track")))
        } catch (e: Exception) { skipped++ }
        for (r in root.children("rte")) try {
            val a = r.children("rtept").map { pt(it) }.toTypedArray()
            if (a.size >= 2) lines.add(RawFeature(gf.createLineString(a), linkedMapOf("name" to r.childText("name"), "type" to "route")))
        } catch (e: Exception) { skipped++ }
        val w = if (skipped > 0) listOf("تخطي $skipped عنصراً تالفاً") else emptyList()
        if (wpts.isNotEmpty()) out += LayerBuilder.build("$baseName (نقاط)", "GPX", Crs.WGS84, wpts, w)
        if (lines.isNotEmpty()) out += LayerBuilder.build("$baseName (مسارات)", "GPX", Crs.WGS84, lines, w)
        return out
    }
}
