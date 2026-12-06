package com.fieldmap.gis

import com.fieldmap.gis.data.GpkgGeom
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.gis.Crs
import com.fieldmap.gis.gis.CsvIO
import com.fieldmap.gis.gis.Geo
import com.fieldmap.gis.gis.GeoJsonIO
import com.fieldmap.gis.gis.GpxIO
import com.fieldmap.gis.gis.Importer
import com.fieldmap.gis.gis.KmlIO
import com.fieldmap.gis.gis.ShapefileIO
import com.fieldmap.gis.gis.SourceFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GeoTest {
    @Test fun equatorDegreeDistance() {
        val d = Geo.distance(Coordinate(0.0, 0.0), Coordinate(1.0, 0.0))
        assertEquals(111319.49, d, 1.0)
    }

    @Test fun geodesicAreaMatchesUtmWithinScaleFactor() {
        // مربع 1 كم تقريباً قرب بغداد: المساحة الجيوديسية مقابل المستوية في UTM (الفرق = معامل مقياس UTM ~0.08%)
        val to = Crs.converter(Crs.WGS84, Crs.utm(38, true))
        val from = Crs.converter(Crs.utm(38, true), Crs.WGS84)
        val o = to(44.4, 33.3)
        val ring = arrayOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1000.0, 0.0), doubleArrayOf(1000.0, 1000.0), doubleArrayOf(0.0, 1000.0), doubleArrayOf(0.0, 0.0))
            .map { val r = from(o[0] + it[0], o[1] + it[1]); Coordinate(r[0], r[1]) }.toTypedArray()
        val a = Geo.ringArea(ring)
        assertEquals(1_000_000.0, a, 2_000.0)
        val gf = GeometryFactory()
        assertEquals(a, Geo.area(gf.createPolygon(ring)), 1e-6)
    }

    @Test fun holesAreSubtracted() {
        val gf = GeometryFactory()
        fun sq(x: Double, y: Double, s: Double) = gf.createLinearRing(arrayOf(Coordinate(x, y), Coordinate(x + s, y), Coordinate(x + s, y + s), Coordinate(x, y + s), Coordinate(x, y)))
        val outer = Geo.ringArea(sq(44.0, 33.0, 0.01).coordinates)
        val hole = Geo.ringArea(sq(44.002, 33.002, 0.002).coordinates)
        val p: Polygon = gf.createPolygon(sq(44.0, 33.0, 0.01), arrayOf(sq(44.002, 33.002, 0.002)))
        assertEquals(outer - hole, Geo.area(p), 1e-3)
    }
}

class CrsTest {
    @Test fun utmKnownPoint() {
        // قيمة مرجعية من proj4js لنفس النقطة
        val r = Crs.converter(Crs.WGS84, Crs.utm(38, true))(44.369, 33.317)
        assertEquals(441265.83, r[0], 0.5)
        assertEquals(3686608.14, r[1], 0.5)
    }

    @Test fun roundTrip() {
        for (d in listOf(Crs.utm(38, true), Crs.WEB_MERCATOR, Crs.utm(36, false))) {
            val lon = 44.2; val lat = if (d.epsg == 32736) -20.0 else 33.1
            val f = Crs.converter(Crs.WGS84, d)(lon, lat)
            val b = Crs.converter(d, Crs.WGS84)(f[0], f[1])
            assertEquals(lon, b[0], 1e-7); assertEquals(lat, b[1], 1e-7)
        }
    }

    @Test fun webMercatorKnown() {
        val r = Crs.converter(Crs.WGS84, Crs.WEB_MERCATOR)(180.0, 0.0)
        assertEquals(20037508.34, r[0], 0.01)
    }

    @Test fun detectPrj() {
        val utm = "PROJCS[\"WGS_1984_UTM_Zone_38N\",GEOGCS[\"GCS_WGS_1984\",DATUM[\"D_WGS_1984\",SPHEROID[\"WGS_1984\",6378137.0,298.257223563]],PRIMEM[\"Greenwich\",0.0],UNIT[\"Degree\",0.0174532925199433]],PROJECTION[\"Transverse_Mercator\"],UNIT[\"Meter\",1.0]]"
        assertEquals(32638, Crs.detectFromPrj(utm)?.epsg)
        val geo = "GEOGCS[\"GCS_WGS_1984\",DATUM[\"D_WGS_1984\",SPHEROID[\"WGS_1984\",6378137.0,298.257223563]],PRIMEM[\"Greenwich\",0.0],UNIT[\"Degree\",0.0174532925199433]]"
        assertEquals(4326, Crs.detectFromPrj(geo)?.epsg)
        assertNull(Crs.detectFromPrj("PROJCS[\"Some_Local_Grid\",GEOGCS[\"GCS_Other\"],PROJECTION[\"Lambert_Conformal_Conic\"]]"))
        assertNull(Crs.detectFromPrj(""))
    }
}

class FormatsTest {
    private val geojson = """{"type":"FeatureCollection","features":[
      {"type":"Feature","properties":{"name":"بغداد","n":5,"x":1.5,"ok":true},"geometry":{"type":"Point","coordinates":[44.4,33.3]}},
      {"type":"Feature","properties":{"name":"قطعة","n":null},"geometry":{"type":"Polygon","coordinates":[[[44,33],[44.1,33],[44.1,33.1],[44,33.1],[44,33]]]}},
      {"type":"Feature","properties":{"name":"بلا شكل"},"geometry":null}]}"""

    @Test fun geoJsonSplitsKindsAndKeepsArabic() {
        val ls = GeoJsonIO.parse(geojson, "t")
        assertEquals(setOf(GeomKind.POINT, GeomKind.POLYGON, GeomKind.NONE), ls.map { it.kind }.toSet())
        val pts = ls.first { it.kind == GeomKind.POINT }
        assertEquals("بغداد", pts.features[0].attrs["name"])
        assertEquals(FieldType.INTEGER, pts.fields.first { it.name == "n" }.type)
        assertEquals(FieldType.REAL, pts.fields.first { it.name == "x" }.type)
        assertEquals(FieldType.BOOL, pts.fields.first { it.name == "ok" }.type)
    }

    @Test fun geoJsonRoundTrip() {
        val p = GeoJsonIO.parse(geojson, "t").first { it.kind == GeomKind.POLYGON }
        val again = GeoJsonIO.parse(GeoJsonIO.write(p.features, p.fields), "t").first { it.kind == GeomKind.POLYGON }
        assertEquals(1, again.features.size)
        assertEquals(p.features[0].geom!!.area, again.features[0].geom!!.area, 1e-12)
    }

    @Test fun geoJsonLegacyCrs() {
        val s = """{"type":"FeatureCollection","crs":{"type":"name","properties":{"name":"urn:ogc:def:crs:EPSG::32638"}},"features":[{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[441265,3686608]}}]}"""
        assertEquals(32638, GeoJsonIO.parse(s, "t")[0].crs?.epsg)
    }

    @Test fun kmlParsesPointAndPolygonWithHole() {
        val kml = """<?xml version="1.0" encoding="UTF-8"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document><Folder><name>مجلد</name>
          <Placemark><name>نقطة</name><Point><coordinates>44.4,33.3,0</coordinates></Point></Placemark>
          <Placemark><name>مضلع</name><Polygon><outerBoundaryIs><LinearRing><coordinates>44,33 44.1,33 44.1,33.1 44,33.1 44,33</coordinates></LinearRing></outerBoundaryIs>
          <innerBoundaryIs><LinearRing><coordinates>44.02,33.02 44.04,33.02 44.04,33.04 44.02,33.04 44.02,33.02</coordinates></LinearRing></innerBoundaryIs></Polygon></Placemark>
          </Folder></Document></kml>"""
        val ls = KmlIO.parse(kml.toByteArray(), "k")
        assertEquals(2, ls.size)
        val poly = ls.first { it.kind == GeomKind.POLYGON }.features[0].geom as Polygon
        assertEquals(1, poly.numInteriorRing)
        assertEquals("مجلد", ls.first { it.kind == GeomKind.POINT }.features[0].attrs["folder"])
    }

    @Test fun gpxWaypointsAndTracks() {
        val gpx = """<gpx><wpt lat="33.3" lon="44.4"><name>a</name><ele>5</ele></wpt><trk><name>t</name><trkseg><trkpt lat="33" lon="44"/><trkpt lat="33.1" lon="44"/></trkseg></trk></gpx>"""
        val ls = GpxIO.parse(gpx.toByteArray(), "g")
        assertEquals(setOf(GeomKind.POINT, GeomKind.LINE), ls.map { it.kind }.toSet())
    }

    @Test fun csvArabicHeadersAndDigits() {
        val ls = CsvIO.parse("الاسم,خط العرض,خط الطول\nأ,33.3,44.4\nب,٣٣٫٥,٤٤٫٥\nسيء,abc,44\n".toByteArray(), "c")
        assertEquals(1, ls.size)
        assertEquals(2, ls[0].features.size)
        assertEquals(33.5, ls[0].features[1].geom!!.coordinate.y, 1e-9)
        assertTrue(ls[0].warnings.any { it.contains("غير صالحة") })
    }

    @Test fun csvWindows1256AndSemicolonDecimalComma() {
        val bytes = "الاسم;lat;lon\nبغداد;33,3;44,4\n".toByteArray(charset("windows-1256"))
        val ls = CsvIO.parse(bytes, "c")
        assertEquals("بغداد", ls[0].features[0].attrs["الاسم"])
        assertEquals(33.3, ls[0].features[0].geom!!.coordinate.y, 1e-9)
    }

    @Test fun csvWithoutCoordsIsPlainTable() {
        val ls = CsvIO.parse("a,b\n1,2\n3,4\n".toByteArray(), "c")
        assertEquals(GeomKind.NONE, ls[0].kind)
        assertEquals(FieldType.INTEGER, ls[0].fields[0].type)
    }

    @Test fun unsupportedFormatsAreReportedHonestly() {
        val out = Importer.parse(listOf(SourceFile("data.xlsx", ByteArray(4)), SourceFile("x.gdb", ByteArray(1))))
        assertTrue(out.layers.isEmpty())
        assertEquals(2, out.errors.size)
    }
}

class ShapefileTest {
    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    private fun shpFile(type: Int, records: List<ByteArray>): ByteArray {
        val total = 100 + records.sumOf { 8 + it.size }
        val bb = ByteBuffer.allocate(total)
        bb.order(ByteOrder.BIG_ENDIAN); bb.putInt(9994); bb.position(24); bb.putInt(total / 2)
        bb.order(ByteOrder.LITTLE_ENDIAN); bb.putInt(1000); bb.putInt(type); bb.position(100)
        records.forEachIndexed { i, r -> bb.order(ByteOrder.BIG_ENDIAN); bb.putInt(i + 1); bb.putInt(r.size / 2); bb.put(r) }
        return bb.array()
    }

    private fun dbf(names: List<String>, rows: List<List<String>>, len: Int = 20): ByteArray {
        val hl = 32 + 32 * names.size + 1
        val rl = 1 + len * names.size
        val bb = le(hl + rl * rows.size + 1)
        bb.put(0, 3); bb.putInt(4, rows.size); bb.putShort(8, hl.toShort()); bb.putShort(10, rl.toShort())
        names.forEachIndexed { i, n ->
            val p = 32 + 32 * i
            n.toByteArray().forEachIndexed { k, b -> bb.put(p + k, b) }
            bb.put(p + 11, 'C'.code.toByte()); bb.put(p + 16, len.toByte())
        }
        bb.put(hl - 1, 0x0D)
        rows.forEachIndexed { r, row ->
            var p = hl + r * rl
            bb.put(p, ' '.code.toByte()); p++
            row.forEach { v ->
                val b = v.toByteArray(); for (k in 0 until len) bb.put(p + k, if (k < b.size) b[k] else ' '.code.toByte()); p += len
            }
        }
        return bb.array()
    }

    private fun pointRec(x: Double, y: Double) = le(20).putInt(1).putDouble(x).putDouble(y).array()

    @Test fun pointsWithArabicUtf8Attributes() {
        val files = mapOf(
            "shp" to shpFile(1, listOf(pointRec(441265.0, 3686608.0), pointRec(441300.0, 3686700.0))),
            "dbf" to dbf(listOf("NAME"), listOf(listOf("بغداد"), listOf("كربلاء"))),
            "cpg" to "UTF-8".toByteArray(),
            "prj" to "PROJCS[\"WGS 84 / UTM zone 38N\",GEOGCS[\"WGS 84\",DATUM[\"WGS_1984\"]],AUTHORITY[\"EPSG\",\"32638\"]]".toByteArray(),
        )
        val p = ShapefileIO.read("pts", files)
        assertEquals(2, p.features.size)
        assertEquals("كربلاء", p.features[1].attrs["NAME"])
        assertEquals(32638, p.crs?.epsg)
        val w = Importer.toWgs84(p, p.crs!!)
        assertEquals(44.369, w.features[0].geom!!.coordinate.x, 0.001)
    }

    @Test fun missingPrjMeansNoGuess() {
        val p = ShapefileIO.read("pts", mapOf("shp" to shpFile(1, listOf(pointRec(1.0, 2.0)))))
        assertNull(p.crs)
        assertTrue(p.warnings.any { it.contains("prj") })
    }

    @Test fun polygonWithHole() {
        // خارجي باتجاه عقارب الساعة، والفتحة عكسها
        val outer = listOf(0.0 to 0.0, 0.0 to 10.0, 10.0 to 10.0, 10.0 to 0.0, 0.0 to 0.0)
        val hole = listOf(2.0 to 2.0, 4.0 to 2.0, 4.0 to 4.0, 2.0 to 4.0, 2.0 to 2.0)
        val pts = outer + hole
        val bb = le(4 + 32 + 8 + 8 + 16 * pts.size)
        bb.putInt(5); bb.position(36); bb.putInt(2); bb.putInt(pts.size); bb.putInt(0); bb.putInt(outer.size)
        pts.forEach { bb.putDouble(it.first); bb.putDouble(it.second) }
        val r = ShapefileIO.parseShp(shpFile(5, listOf(bb.array())))
        val g = r.geoms[0] as Polygon
        assertEquals(1, g.numInteriorRing)
        assertEquals(100.0 - 4.0, g.area, 1e-9)
    }

    @Test fun zipOfShapefileIsExpanded() {
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bos).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("d/a.shp")); z.write(shpFile(1, listOf(pointRec(44.0, 33.0)))); z.closeEntry()
            z.putNextEntry(java.util.zip.ZipEntry("d/a.prj")); z.write("GEOGCS[\"GCS_WGS_1984\",DATUM[\"D_WGS_1984\"]]".toByteArray()); z.closeEntry()
        }
        val out = Importer.parse(listOf(SourceFile("a.zip", bos.toByteArray())))
        assertEquals(1, out.layers.size)
        assertEquals(4326, out.layers[0].crs?.epsg)
    }
}

class GpkgGeomTest {
    @Test fun encodeDecodeRoundTrip() {
        val gf = GeometryFactory()
        val g = gf.createPolygon(arrayOf(Coordinate(44.0, 33.0), Coordinate(44.1, 33.0), Coordinate(44.1, 33.1), Coordinate(44.0, 33.0)))
        val b = GpkgGeom.encode(g, 4326)
        assertEquals('G'.code.toByte(), b[0]); assertEquals('P'.code.toByte(), b[1])
        val d = GpkgGeom.decode(b)
        assertNotNull(d)
        assertEquals(g.area, d!!.area, 1e-12)
    }

    @Test fun emptyGeometry() {
        assertNull(GpkgGeom.decode(GpkgGeom.encode(null, 4326)))
    }
}
