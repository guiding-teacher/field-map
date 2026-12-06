package com.fieldmap.gis.gis

import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.CoordinateFilter
import org.locationtech.jts.geom.Geometry
import org.locationtech.proj4j.CRSFactory
import org.locationtech.proj4j.CoordinateReferenceSystem
import org.locationtech.proj4j.CoordinateTransform
import org.locationtech.proj4j.CoordinateTransformFactory
import org.locationtech.proj4j.ProjCoordinate
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.tan

/** أنظمة الإحداثيات المدعومة فعلياً وتحويل حقيقي بينها (ليس تغيير اسم فقط) */
object Crs {
    data class Def(val epsg: Int, val name: String, val proj: String) {
        override fun toString() = "EPSG:$epsg — $name"
    }

    private const val R = 6378137.0

    val WGS84 = Def(4326, "WGS 84", "+proj=longlat +datum=WGS84 +no_defs")
    /** Web Mercator كروي: يحسب يدوياً لعدم الاعتماد على تعريفات خارجية */
    val WEB_MERCATOR = Def(3857, "WGS 84 / Pseudo-Mercator", "")

    val all: List<Def> by lazy {
        buildList {
            add(WGS84)
            add(WEB_MERCATOR)
            // نطاقات UTM العراق والجوار أولاً
            val first = listOf(37, 38, 39, 36, 40)
            for (z in first) add(utm(z, true))
            for (z in 1..60) if (z !in first) add(utm(z, true))
            for (z in 1..60) add(utm(z, false))
        }
    }

    fun utm(zone: Int, north: Boolean) = Def(
        (if (north) 32600 else 32700) + zone,
        "WGS 84 / UTM zone $zone${if (north) "N" else "S"}",
        "+proj=utm +zone=$zone ${if (north) "" else "+south "}+datum=WGS84 +units=m +no_defs",
    )

    fun byEpsg(code: Int): Def? = all.firstOrNull { it.epsg == code }

    /** نطاق UTM المناسب لموقع (للمساحات والتسجيل) */
    fun utmFor(lon: Double, lat: Double): Def = utm((((lon + 180) / 6).toInt() % 60 + 60) % 60 + 1, lat >= 0)

    /**
     * يتعرف على النظام من نص .prj. يعيد null عند الغموض ولا يخمّن.
     */
    fun detectFromPrj(wkt: String): Def? {
        val t = wkt.trim()
        if (t.isEmpty()) return null
        // آخر AUTHORITY في النص هو غالباً للنظام نفسه
        val auth = Regex("AUTHORITY\\[\"EPSG\",\"?(\\d+)\"?]").findAll(t).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        if (auth != null) byEpsg(auth)?.let { return it }
        val isProjected = t.startsWith("PROJCS", true) || t.startsWith("PROJCRS", true)
        val wgs = t.contains("WGS_1984", true) || t.contains("WGS 84", true) || t.contains("WGS84", true)
        val m = Regex("UTM[_ ]zone[_ ]?(\\d{1,2})\\s*([NS])?", RegexOption.IGNORE_CASE).find(t)
        if (isProjected && wgs && m != null) {
            val z = m.groupValues[1].toInt()
            val north = !m.groupValues[2].equals("S", true)
            if (z in 1..60) return utm(z, north)
        }
        if (isProjected && wgs && t.contains("Mercator_Auxiliary_Sphere", true)) return WEB_MERCATOR
        if (!isProjected && (t.startsWith("GEOGCS", true) || t.startsWith("GEOGCRS", true)) && wgs) return WGS84
        return null
    }

    private val factory = CRSFactory()
    private val ctf = CoordinateTransformFactory()
    private val crsCache = HashMap<Int, CoordinateReferenceSystem>()

    private fun p4(d: Def): CoordinateReferenceSystem =
        synchronized(crsCache) { crsCache.getOrPut(d.epsg) { factory.createFromParameters("EPSG:${d.epsg}", d.proj) } }

    private fun proj4Step(from: Def, to: Def): (Double, Double) -> DoubleArray {
        val t: CoordinateTransform = ctf.createTransform(p4(from), p4(to))
        val f: (Double, Double) -> DoubleArray = { x, y ->
            val o = ProjCoordinate()
            t.transform(ProjCoordinate(x, y), o)
            doubleArrayOf(o.x, o.y)
        }
        return f
    }

    /** خطوة واحدة إلى WGS84 (lon,lat) */
    private fun toWgs(d: Def): (Double, Double) -> DoubleArray {
        val f: (Double, Double) -> DoubleArray = when (d.epsg) {
            4326 -> ({ x, y -> doubleArrayOf(x, y) })
            3857 -> ({ x, y -> doubleArrayOf(Math.toDegrees(x / R), Math.toDegrees(2 * atan(exp(y / R)) - PI / 2)) })
            else -> proj4Step(d, WGS84)
        }
        return f
    }

    private fun fromWgs(d: Def): (Double, Double) -> DoubleArray {
        val f: (Double, Double) -> DoubleArray = when (d.epsg) {
            4326 -> ({ x, y -> doubleArrayOf(x, y) })
            3857 -> ({ x, y -> doubleArrayOf(R * Math.toRadians(x), R * ln(tan(PI / 4 + Math.toRadians(y.coerceIn(-85.06, 85.06)) / 2))) })
            else -> proj4Step(WGS84, d)
        }
        return f
    }

    private val convCache = HashMap<String, (Double, Double) -> DoubleArray>()

    fun converter(from: Def, to: Def): (Double, Double) -> DoubleArray =
        synchronized(convCache) { convCache.getOrPut("${from.epsg}>${to.epsg}") { buildConverter(from, to) } }

    private fun buildConverter(from: Def, to: Def): (Double, Double) -> DoubleArray {
        val same: (Double, Double) -> DoubleArray = { x, y -> doubleArrayOf(x, y) }
        if (from.epsg == to.epsg) return same
        val a = toWgs(from)
        val b = fromWgs(to)
        val f: (Double, Double) -> DoubleArray = { x, y -> val m = a(x, y); b(m[0], m[1]) }
        return f
    }

    /** يعيد نسخة من الهندسة بعد تحويل كل رؤوسها */
    fun reproject(g: Geometry, from: Def, to: Def): Geometry {
        if (from.epsg == to.epsg) return g
        val conv = converter(from, to)
        val out = g.copy()
        out.apply(object : CoordinateFilter {
            override fun filter(coord: Coordinate) {
                val r = conv(coord.x, coord.y)
                coord.x = r[0]
                coord.y = r[1]
            }
        })
        out.geometryChanged()
        return out
    }
}
