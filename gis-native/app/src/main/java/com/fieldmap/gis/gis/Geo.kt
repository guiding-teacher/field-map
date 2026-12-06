package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.GeomKind
import net.sf.geographiclib.Geodesic
import net.sf.geographiclib.PolygonArea
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryCollection
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.MultiLineString
import org.locationtech.jts.geom.MultiPoint
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon
import java.util.Locale
import kotlin.math.abs

/** قياسات جيوديسية على إهليلج WGS84 (GeographicLib) — دقيقة على أي موقع */
object Geo {
    fun distance(a: Coordinate, b: Coordinate): Double = Geodesic.WGS84.Inverse(a.y, a.x, b.y, b.x).s12

    fun pathLength(cs: Array<Coordinate>): Double {
        var s = 0.0
        for (i in 1 until cs.size) s += distance(cs[i - 1], cs[i])
        return s
    }

    private fun trimClosed(cs: Array<Coordinate>): Array<Coordinate> =
        if (cs.size > 1 && cs.first().equals2D(cs.last())) cs.copyOf(cs.size - 1).requireNoNulls() else cs

    fun ringArea(cs: Array<Coordinate>): Double {
        val pts = trimClosed(cs)
        if (pts.size < 3) return 0.0
        val pa = PolygonArea(Geodesic.WGS84, false)
        for (c in pts) pa.AddPoint(c.y, c.x)
        return abs(pa.Compute(false, true).area)
    }

    fun ringPerimeter(cs: Array<Coordinate>): Double = pathLength(cs.let { if (it.isNotEmpty() && !it.first().equals2D(it.last())) it + it.first() else it })

    fun polygonArea(p: Polygon): Double {
        var a = ringArea(p.exteriorRing.coordinates)
        for (i in 0 until p.numInteriorRing) a -= ringArea(p.getInteriorRingN(i).coordinates)
        return a
    }

    /** المساحة (م²) لكل ما في الهندسة من مضلعات */
    fun area(g: Geometry): Double = when (g) {
        is Polygon -> polygonArea(g)
        is GeometryCollection -> (0 until g.numGeometries).sumOf { area(g.getGeometryN(it)) }
        else -> 0.0
    }

    /** الطول (م) للخطوط، ومحيط المضلعات */
    fun length(g: Geometry): Double = when (g) {
        is LineString -> pathLength(g.coordinates)
        is Polygon -> ringPerimeter(g.exteriorRing.coordinates) + (0 until g.numInteriorRing).sumOf { ringPerimeter(g.getInteriorRingN(it).coordinates) }
        is GeometryCollection -> (0 until g.numGeometries).sumOf { length(g.getGeometryN(it)) }
        else -> 0.0
    }

    fun kindOf(g: Geometry): GeomKind? = when (g) {
        is Point, is MultiPoint -> GeomKind.POINT
        is LineString, is MultiLineString -> GeomKind.LINE
        is Polygon, is MultiPolygon -> GeomKind.POLYGON
        else -> null
    }

    /** يفك GeometryCollection إلى مكوناتها البسيطة */
    fun flatten(g: Geometry): List<Geometry> =
        if (g is GeometryCollection && g !is MultiPoint && g !is MultiLineString && g !is MultiPolygon)
            (0 until g.numGeometries).flatMap { flatten(g.getGeometryN(it)) }
        else listOf(g)
}

/** تنسيق الوحدات؛ مقدار الدونم قابل للتعريف (الافتراضي العراقي 2500 م²) */
object Units {
    @Volatile var dunumM2: Double = 2500.0

    private fun n(v: Double, d: Int) = String.format(Locale.US, "%,.${d}f", v)

    fun length(m: Double): String = if (m >= 1000) "${n(m / 1000, 3)} كم  (${n(m, 1)} م)" else "${n(m, 2)} م"

    fun area(m2: Double): String =
        "${n(m2, 2)} م²  |  ${n(m2 / 10000, 4)} هكتار  |  ${n(m2 / dunumM2, 3)} دونم  |  ${n(m2 / 1e6, 6)} كم²"
}
