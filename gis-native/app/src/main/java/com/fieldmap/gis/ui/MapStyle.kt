package com.fieldmap.gis.ui

import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.domain.LayerInfo
import org.json.JSONObject

/** يبني نمط MapLibre (JSON) من الطبقات؛ البيانات مضمنة محلياً فيعمل العرض دون إنترنت (خريطة الأساس فقط تحتاجه) */
object MapStyle {
    const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"
    private fun q(s: String) = JSONObject.quote(s)

    fun layerIds(l: LayerInfo): List<String> = when (l.kind) {
        GeomKind.POLYGON -> listOf("L_${l.table}_fill", "L_${l.table}_line")
        GeomKind.LINE -> listOf("L_${l.table}_line")
        GeomKind.POINT -> listOf("L_${l.table}_pt")
        GeomKind.NONE -> emptyList()
    }

    fun build(layers: List<LayerInfo>, data: Map<String, String>, basemap: String): String {
        val src = StringBuilder()
        val lay = StringBuilder()
        fun addLayer(json: String) { if (lay.isNotEmpty()) lay.append(','); lay.append(json) }
        fun addSource(id: String, json: String) { if (src.isNotEmpty()) src.append(','); src.append(q(id)).append(':').append(json) }

        addLayer("{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"#e8edf0\"}}")
        when (basemap) {
            "osm" -> {
                addSource("base", "{\"type\":\"raster\",\"tiles\":[\"https://tile.openstreetmap.org/{z}/{x}/{y}.png\"],\"tileSize\":256,\"maxzoom\":19,\"attribution\":\"© OpenStreetMap\"}")
                addLayer("{\"id\":\"base\",\"type\":\"raster\",\"source\":\"base\"}")
            }
            "topo" -> {
                addSource("base", "{\"type\":\"raster\",\"tiles\":[\"https://tile.opentopomap.org/{z}/{x}/{y}.png\"],\"tileSize\":256,\"maxzoom\":17,\"attribution\":\"© OpenStreetMap © OpenTopoMap\"}")
                addLayer("{\"id\":\"base\",\"type\":\"raster\",\"source\":\"base\"}")
            }
        }
        for (l in layers.sortedBy { it.order }) {
            val json = data[l.table] ?: continue
            if (!l.visible || l.kind == GeomKind.NONE) continue
            val s = "s_${l.table}"
            val c = q(l.color)
            val o = l.opacity
            addSource(s, "{\"type\":\"geojson\",\"data\":$json}")
            when (l.kind) {
                GeomKind.POLYGON -> {
                    addLayer("{\"id\":\"L_${l.table}_fill\",\"type\":\"fill\",\"source\":\"$s\",\"paint\":{\"fill-color\":$c,\"fill-opacity\":${o * 0.5}}}")
                    addLayer("{\"id\":\"L_${l.table}_line\",\"type\":\"line\",\"source\":\"$s\",\"paint\":{\"line-color\":$c,\"line-width\":1.8,\"line-opacity\":$o}}")
                }
                GeomKind.LINE -> addLayer("{\"id\":\"L_${l.table}_line\",\"type\":\"line\",\"source\":\"$s\",\"paint\":{\"line-color\":$c,\"line-width\":3,\"line-opacity\":$o}}")
                else -> addLayer("{\"id\":\"L_${l.table}_pt\",\"type\":\"circle\",\"source\":\"$s\",\"paint\":{\"circle-radius\":5.5,\"circle-color\":$c,\"circle-opacity\":$o,\"circle-stroke-color\":\"#ffffff\",\"circle-stroke-width\":1.5}}")
            }
        }
        // طبقة القياس المؤقتة فوق الجميع
        addSource("measure", "{\"type\":\"geojson\",\"data\":$EMPTY}")
        addLayer("{\"id\":\"m_fill\",\"type\":\"fill\",\"source\":\"measure\",\"filter\":[\"==\",[\"geometry-type\"],\"Polygon\"],\"paint\":{\"fill-color\":\"#f97316\",\"fill-opacity\":0.25}}")
        addLayer("{\"id\":\"m_line\",\"type\":\"line\",\"source\":\"measure\",\"filter\":[\"==\",[\"geometry-type\"],\"LineString\"],\"paint\":{\"line-color\":\"#f97316\",\"line-width\":3,\"line-dasharray\":[2,1]}}")
        addLayer("{\"id\":\"m_pts\",\"type\":\"circle\",\"source\":\"measure\",\"filter\":[\"==\",[\"geometry-type\"],\"Point\"],\"paint\":{\"circle-radius\":6,\"circle-color\":\"#ffffff\",\"circle-stroke-color\":\"#f97316\",\"circle-stroke-width\":3}}")
        return "{\"version\":8,\"sources\":{$src},\"layers\":[$lay]}"
    }

    /** نقاط القياس كـ GeoJSON: رؤوس + خط (أو مضلع) */
    fun measureJson(pts: List<DoubleArray>, area: Boolean): String {
        if (pts.isEmpty()) return EMPTY
        val f = ArrayList<String>()
        pts.forEach { f.add("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Point\",\"coordinates\":[${it[0]},${it[1]}]}}") }
        if (pts.size >= 2) {
            val ring = pts.joinToString(",") { "[${it[0]},${it[1]}]" }
            f.add("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[$ring${if (area && pts.size >= 3) ",[${pts[0][0]},${pts[0][1]}]" else ""}]}}")
        }
        if (area && pts.size >= 3) {
            val ring = (pts + listOf(pts[0])).joinToString(",") { "[${it[0]},${it[1]}]" }
            f.add("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[$ring]]}}")
        }
        return "{\"type\":\"FeatureCollection\",\"features\":[${f.joinToString(",")}]}"
    }
}
