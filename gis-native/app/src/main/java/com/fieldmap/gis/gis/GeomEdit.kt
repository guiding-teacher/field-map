package com.fieldmap.gis.gis

import com.fieldmap.gis.domain.GeomKind
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.MultiLineString
import org.locationtech.jts.geom.MultiPoint
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.util.GeometryFixer
import org.locationtech.jts.operation.linemerge.LineMerger
import org.locationtech.jts.operation.polygonize.Polygonizer
import org.locationtech.jts.operation.union.UnaryUnionOp
import org.locationtech.jts.operation.valid.IsValidOp
import kotlin.math.cos
import kotlin.math.hypot

/** تعديل الرؤوس والعمليات الهندسية على الهندسات (WGS84). منطق خالص قابل للاختبار */
object GeomEdit {
    private val gf = GeometryFactory()

    /** مرجع رأس: الجزء، الحلقة (0 = الخارجية أو الخط)، الفهرس داخل الحلقة */
    data class VRef(val part: Int, val ring: Int, val idx: Int)

    private fun parts(g: Geometry): MutableList<MutableList<Array<Coordinate>>> =
        (0 until g.numGeometries).map { i ->
            when (val p = g.getGeometryN(i)) {
                is Point -> mutableListOf(arrayOf(Coordinate(p.coordinate)))
                is LineString -> mutableListOf(p.coordinates.map { Coordinate(it) }.toTypedArray())
                is Polygon -> (listOf(p.exteriorRing) + (0 until p.numInteriorRing).map { p.getInteriorRingN(it) })
                    .map { r -> r.coordinates.map { Coordinate(it) }.toTypedArray() }.toMutableList()
                else -> mutableListOf()
            }
        }.toMutableList()

    private fun build(orig: Geometry, ps: List<List<Array<Coordinate>>>): Geometry? {
        val kind = Geo.kindOf(orig) ?: return null
        if (ps.isEmpty()) return null
        val multi = orig.numGeometries > 1 || orig is MultiPoint || orig is MultiLineString || orig is MultiPolygon
        return when (kind) {
            GeomKind.POINT -> { val pts = ps.map { gf.createPoint(it[0][0]) }; if (multi) gf.createMultiPoint(pts.toTypedArray()) else pts[0] }
            GeomKind.LINE -> { val ls = ps.map { gf.createLineString(it[0]) }; if (multi) gf.createMultiLineString(ls.toTypedArray()) else ls[0] }
            GeomKind.POLYGON -> {
                val polys = ps.map { r -> gf.createPolygon(gf.createLinearRing(r[0]), r.drop(1).map { gf.createLinearRing(it) }.toTypedArray()) }
                if (multi) gf.createMultiPolygon(polys.toTypedArray()) else polys[0]
            }
            else -> null
        }
    }

    /** كل الرؤوس (بدون تكرار نقطة إغلاق المضلع) */
    fun vertices(g: Geometry): List<Pair<VRef, Coordinate>> {
        val out = ArrayList<Pair<VRef, Coordinate>>()
        val isPoly = Geo.kindOf(g) == GeomKind.POLYGON
        parts(g).forEachIndexed { pi, rings ->
            rings.forEachIndexed { ri, a ->
                val n = if (isPoly) a.size - 1 else a.size
                for (i in 0 until n) out.add(VRef(pi, ri, i) to a[i])
            }
        }
        return out
    }

    fun moveVertex(g: Geometry, v: VRef, c: Coordinate): Geometry? {
        val ps = parts(g)
        val a = ps[v.part][v.ring]
        a[v.idx] = Coordinate(c.x, c.y)
        if (Geo.kindOf(g) == GeomKind.POLYGON && (v.idx == 0 || v.idx == a.size - 1)) { a[0] = Coordinate(c.x, c.y); a[a.size - 1] = Coordinate(c.x, c.y) }
        return build(g, ps)
    }

    /** يحذف رأساً؛ إن لم يبق للحلقة حد أدنى تُحذف الحلقة أو الجزء. يعيد null إذا لم يبق شيء */
    fun deleteVertex(g: Geometry, v: VRef): Geometry? {
        val ps = parts(g)
        val kind = Geo.kindOf(g)
        val rings = ps[v.part]
        val a = rings[v.ring]
        val min = if (kind == GeomKind.POLYGON) 4 else if (kind == GeomKind.LINE) 2 else 1
        if (a.size <= min) {
            if (kind == GeomKind.POLYGON && v.ring > 0) rings.removeAt(v.ring) else ps.removeAt(v.part)
        } else if (kind == GeomKind.POLYGON && (v.idx == 0 || v.idx == a.size - 1)) {
            val b = a.toMutableList(); b.removeAt(0); b[b.size - 1] = Coordinate(b[0]); rings[v.ring] = b.toTypedArray()
        } else {
            val b = a.toMutableList(); b.removeAt(v.idx); rings[v.ring] = b.toTypedArray()
        }
        return build(g, ps)
    }

    private fun segDist(p: Coordinate, a: Coordinate, b: Coordinate, k: Double): Double {
        val ax = a.x * k; val bx = b.x * k; val px = p.x * k
        val dx = bx - ax; val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((px - ax) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * dx), p.y - (a.y + t * dy))
    }

    /** يدرج رأساً جديداً عند [c] في أقرب ضلع */
    fun insertVertex(g: Geometry, c: Coordinate): Geometry? {
        if (Geo.kindOf(g) == GeomKind.POINT) return g
        val ps = parts(g)
        val k = cos(Math.toRadians(c.y))
        var best = Triple(0, 0, 0); var bd = Double.MAX_VALUE
        ps.forEachIndexed { pi, rings -> rings.forEachIndexed { ri, a ->
            for (i in 0 until a.size - 1) { val d = segDist(c, a[i], a[i + 1], k); if (d < bd) { bd = d; best = Triple(pi, ri, i) } }
        } }
        val (pi, ri, i) = best
        val b = ps[pi][ri].toMutableList(); b.add(i + 1, Coordinate(c.x, c.y)); ps[pi][ri] = b.toTypedArray()
        return build(g, ps)
    }

    /** يضيف نهاية خط جديدة (للخط المفرد) */
    fun translate(g: Geometry, dx: Double, dy: Double): Geometry {
        val c = g.copy()
        c.apply(object : org.locationtech.jts.geom.CoordinateFilter { override fun filter(coord: Coordinate) { coord.x += dx; coord.y += dy } })
        c.geometryChanged()
        return c
    }

    fun validity(g: Geometry): String? = IsValidOp(g).validationError?.message

    fun fix(g: Geometry): Geometry = GeometryFixer.fix(g)

    // ---------- عمليات متعددة المعالم ----------
    fun merge(kind: GeomKind, gs: List<Geometry>): Geometry? = when (kind) {
        GeomKind.POLYGON -> UnaryUnionOp.union(gs)
        GeomKind.LINE -> { val m = LineMerger(); gs.forEach { m.add(it) }; val r = m.mergedLineStrings.map { it as LineString }; if (r.size == 1) r[0] else gf.createMultiLineString(r.toTypedArray()) }
        GeomKind.POINT -> gf.createMultiPoint(gs.flatMap { g -> (0 until g.numGeometries).map { g.getGeometryN(it) as Point } }.toTypedArray())
        else -> null
    }

    fun subtract(a: Geometry, others: List<Geometry>): Geometry = a.difference(UnaryUnionOp.union(others))

    fun intersect(gs: List<Geometry>): Geometry = gs.drop(1).fold(gs[0]) { acc, g -> acc.intersection(g) }

    /** تقسيم خط/مضلع بخط قطع. يعيد القطع الناتجة (قطعة واحدة = لم يحدث تقسيم) */
    fun split(g: Geometry, cut: LineString): List<Geometry> {
        return when (Geo.kindOf(g)) {
            GeomKind.POLYGON -> {
                val pz = Polygonizer()
                pz.add(g.boundary.union(cut))
                @Suppress("UNCHECKED_CAST")
                (pz.polygons as Collection<Polygon>).filter { g.covers(it.interiorPoint) }
            }
            GeomKind.LINE -> { val d = g.difference(cut); (0 until d.numGeometries).map { d.getGeometryN(it) } }
            else -> listOf(g)
        }
    }

    fun explode(g: Geometry): List<Geometry> = (0 until g.numGeometries).map { g.getGeometryN(it) }

    /** حرم بالمتر: تحويل إلى UTM المناسب ثم buffer ثم عودة إلى WGS84 */
    fun bufferMeters(g: Geometry, m: Double): Geometry {
        val c = g.centroid.coordinate ?: g.coordinate
        val utm = Crs.utmFor(c.x, c.y)
        val b = Crs.reproject(g, Crs.WGS84, utm).buffer(m, 16)
        return Crs.reproject(b, utm, Crs.WGS84)
    }

    /** أقرب رأس مرشح ضمن مسافة [tolM] متراً، وإلا null */
    fun snap(c: Coordinate, candidates: Iterable<Coordinate>, tolM: Double): Coordinate? {
        var best: Coordinate? = null; var bd = tolM
        for (q in candidates) {
            if (kotlin.math.abs(q.y - c.y) > tolM / 111000.0 * 1.5) continue
            val d = Geo.distance(c, q)
            if (d <= bd) { bd = d; best = q }
        }
        return best
    }

    /** يستخرج من ناتج عملية ما يطابق نوع الطبقة فقط (مثلاً مضلعات من تقاطع مختلط) */
    fun coerce(kind: GeomKind, g: Geometry?): Geometry? {
        if (g == null || g.isEmpty) return null
        val simple = Geo.flatten(g).flatMap { explode(it) }.filter { Geo.kindOf(it) == kind && !it.isEmpty }
        if (simple.isEmpty()) return null
        if (simple.size == 1) return simple[0]
        return when (kind) {
            GeomKind.POINT -> gf.createMultiPoint(simple.map { it as Point }.toTypedArray())
            GeomKind.LINE -> gf.createMultiLineString(simple.map { it as LineString }.toTypedArray())
            else -> gf.createMultiPolygon(simple.map { it as Polygon }.toTypedArray())
        }
    }
}
