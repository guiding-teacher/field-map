package com.fieldmap.gis

import com.fieldmap.gis.domain.Feature
import com.fieldmap.gis.domain.FieldDef
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.gis.Crs
import com.fieldmap.gis.gis.Expr
import com.fieldmap.gis.gis.Geo
import com.fieldmap.gis.gis.GeomEdit
import com.fieldmap.gis.gis.Importer
import com.fieldmap.gis.gis.RowContext
import com.fieldmap.gis.gis.ShapefileIO
import com.fieldmap.gis.gis.ShapefileWriter
import com.fieldmap.gis.gis.SourceFile
import com.fieldmap.gis.gis.Stats
import com.fieldmap.gis.gis.TextExporters
import com.fieldmap.gis.gis.XlsxIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Polygon
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val gf = GeometryFactory()
private fun sq(x: Double, y: Double, s: Double): Polygon = gf.createPolygon(arrayOf(Coordinate(x, y), Coordinate(x + s, y), Coordinate(x + s, y + s), Coordinate(x, y + s), Coordinate(x, y)))

class GeomEditTest {
    @Test fun moveVertexKeepsPolygonClosed() {
        val p = sq(44.0, 33.0, 0.01)
        val r = GeomEdit.moveVertex(p, GeomEdit.VRef(0, 0, 0), Coordinate(43.99, 32.99)) as Polygon
        assertEquals(r.exteriorRing.getCoordinateN(0), r.exteriorRing.getCoordinateN(r.exteriorRing.numPoints - 1))
        assertEquals(43.99, r.exteriorRing.getCoordinateN(0).x, 1e-12)
    }

    @Test fun deleteVertexAndCollapse() {
        val p = sq(44.0, 33.0, 0.01)
        assertEquals(4, GeomEdit.vertices(p).size)
        val tri = GeomEdit.deleteVertex(p, GeomEdit.VRef(0, 0, 2)) as Polygon
        assertEquals(3, GeomEdit.vertices(tri).size)
        assertNull(GeomEdit.deleteVertex(tri, GeomEdit.VRef(0, 0, 1))) // لا يبقى مضلع
        val l = gf.createLineString(arrayOf(Coordinate(0.0, 0.0), Coordinate(1.0, 1.0)))
        assertNull(GeomEdit.deleteVertex(l, GeomEdit.VRef(0, 0, 0)))
    }

    @Test fun deleteFirstVertexRecloses() {
        val p = sq(44.0, 33.0, 0.01)
        val r = GeomEdit.deleteVertex(p, GeomEdit.VRef(0, 0, 0)) as Polygon
        assertEquals(r.exteriorRing.getCoordinateN(0), r.exteriorRing.getCoordinateN(r.exteriorRing.numPoints - 1))
        assertTrue(r.isValid)
    }

    @Test fun insertVertexOnNearestEdge() {
        val l = gf.createLineString(arrayOf(Coordinate(0.0, 0.0), Coordinate(1.0, 0.0), Coordinate(1.0, 1.0)))
        val r = GeomEdit.insertVertex(l, Coordinate(0.5, 0.01)) as LineString
        assertEquals(4, r.numPoints)
        assertEquals(0.5, r.getCoordinateN(1).x, 1e-12)
    }

    @Test fun mergeSubtractIntersect() {
        val a = sq(44.0, 33.0, 0.01); val b = sq(44.005, 33.0, 0.01)
        val u = GeomEdit.merge(GeomKind.POLYGON, listOf(a, b))!!
        assertEquals(1, u.numGeometries)
        assertEquals(Geo.area(a) + Geo.area(b) - Geo.area(GeomEdit.intersect(listOf(a, b))), Geo.area(u), 1.0)
        assertEquals(Geo.area(a) - Geo.area(GeomEdit.intersect(listOf(a, b))), Geo.area(GeomEdit.subtract(a, listOf(b))), 1.0)
    }

    @Test fun splitPolygonByLine() {
        val a = sq(44.0, 33.0, 0.01)
        val cut = gf.createLineString(arrayOf(Coordinate(44.005, 32.99), Coordinate(44.005, 33.02)))
        val parts = GeomEdit.split(a, cut)
        assertEquals(2, parts.size)
        assertEquals(Geo.area(a), parts.sumOf { Geo.area(it) }, 1.0)
    }

    @Test fun splitLine() {
        val l = gf.createLineString(arrayOf(Coordinate(44.0, 33.0), Coordinate(44.01, 33.0)))
        val cut = gf.createLineString(arrayOf(Coordinate(44.005, 32.99), Coordinate(44.005, 33.01)))
        assertEquals(2, GeomEdit.split(l, cut).size)
    }

    @Test fun mergeLinesChainsThem() {
        val a = gf.createLineString(arrayOf(Coordinate(0.0, 0.0), Coordinate(1.0, 0.0)))
        val b = gf.createLineString(arrayOf(Coordinate(1.0, 0.0), Coordinate(2.0, 0.0)))
        assertEquals(3, GeomEdit.merge(GeomKind.LINE, listOf(a, b))!!.numPoints)
    }

    @Test fun explodeAndFix() {
        val mp = gf.createMultiPolygon(arrayOf(sq(0.0, 0.0, 1.0), sq(5.0, 5.0, 1.0)))
        assertEquals(2, GeomEdit.explode(mp).size)
        val bow = gf.createPolygon(arrayOf(Coordinate(0.0, 0.0), Coordinate(1.0, 1.0), Coordinate(1.0, 0.0), Coordinate(0.0, 1.0), Coordinate(0.0, 0.0)))
        assertNotNull(GeomEdit.validity(bow))
        assertNull(GeomEdit.validity(GeomEdit.fix(bow)))
    }

    @Test fun bufferInMetersIsAccurate() {
        val p = gf.createPoint(Coordinate(44.4, 33.3))
        val b = GeomEdit.bufferMeters(p, 100.0)
        // دائرة نصف قطرها 100 م: مساحة ~31416 م² (فرق ضئيل بسبب التقريب إلى 16 قطعة/ربع)
        assertEquals(31416.0, Geo.area(b), 150.0)
    }

    @Test fun snapToNearest() {
        val c = Coordinate(44.0, 33.0)
        val s = GeomEdit.snap(c, listOf(Coordinate(44.00002, 33.0), Coordinate(44.01, 33.0)), 5.0)
        assertEquals(44.00002, s!!.x, 1e-12)
        assertNull(GeomEdit.snap(c, listOf(Coordinate(44.01, 33.0)), 5.0))
    }
}

class ExprTest {
    private fun ctx(vararg f: Pair<String, Any?>) = object : RowContext {
        val m = mapOf(*f)
        override fun field(name: String) = m[name]
        override fun special(name: String): Any? = if (name == "area") 2500.0 else null
    }

    private fun ev(t: String, c: RowContext = ctx()) = Expr.compile(t)(c)

    @Test fun arithmetic() {
        assertEquals(14.0, ev("2 + 3 * 4"))
        assertEquals(20.0, ev("(2 + 3) * 4"))
        assertEquals(-3.0, ev("-3"))
        assertNull(ev("1 / 0"))
    }

    @Test fun fieldsAndSpecials() {
        val c = ctx("طول" to 12.0, "اسم" to "بغداد")
        assertEquals(24.0, ev("[طول] * 2", c))
        assertEquals(1.0, ev("\$area / 2500"))
        assertEquals("بغداد-1", ev("[اسم] || '-' || 1", c))
        assertEquals("بغداد", ev("lower(upper([اسم]))", c))
    }

    @Test fun functionsAndConditions() {
        assertEquals(3.14, ev("round(3.14159, 2)"))
        assertEquals("كبير", ev("if(\$area > 1000, 'كبير', 'صغير')"))
        assertEquals("b", ev("coalesce(null, 'b')"))
        assertEquals("ell", ev("substr('hello', 2, 3)"))
        assertEquals(true, ev("1 < 2 and 3 >= 3"))
    }

    @Test(expected = IllegalArgumentException::class) fun unknownFunctionFails() { ev("evil(1)") }
    @Test(expected = IllegalArgumentException::class) fun unbalancedFails() { ev("(1 + 2") }

    @Test fun statsNumericAndText() {
        val s = Stats.of(listOf(1L, 2L, 3L, null))
        assertTrue(s.numeric); assertEquals(6.0, s.sum, 1e-9); assertEquals(2.0, s.mean, 1e-9); assertEquals(1, s.nulls)
        assertEquals(false, Stats.of(listOf("a", "b", "a")).numeric)
        assertEquals(2, Stats.of(listOf("a", "b", "a")).unique)
    }
}

class ExportTest {
    private val fields = listOf(FieldDef("الاسم", FieldType.TEXT), FieldDef("قيمة", FieldType.REAL), FieldDef("عدد", FieldType.INTEGER))

    @Test fun shapefileRoundTripPolygonsWithHolesAndArabic() {
        val outer = gf.createLinearRing(arrayOf(Coordinate(44.0, 33.0), Coordinate(44.0, 33.1), Coordinate(44.1, 33.1), Coordinate(44.1, 33.0), Coordinate(44.0, 33.0)))
        val hole = gf.createLinearRing(arrayOf(Coordinate(44.02, 33.02), Coordinate(44.04, 33.02), Coordinate(44.04, 33.04), Coordinate(44.02, 33.04), Coordinate(44.02, 33.02)))
        val g = gf.createPolygon(outer, arrayOf(hole))
        val feats = listOf(Feature(1, g, mapOf("الاسم" to "كربلاء المقدسة", "قيمة" to 12.5, "عدد" to 7L)), Feature(2, sq(45.0, 33.0, 0.01), mapOf("الاسم" to "نجف", "قيمة" to null, "عدد" to null)))
        val files = ShapefileWriter.write(GeomKind.POLYGON, fields, feats, Crs.WGS84)
        val back = ShapefileIO.read("t", files)
        assertEquals(2, back.features.size)
        assertEquals(1, (back.features[0].geom as Polygon).numInteriorRing)
        assertEquals(Geo.area(g), Geo.area(back.features[0].geom!!), 1e-6)
        assertEquals("كربلاء المقدسة", back.features[0].attrs.values.first())
        assertEquals(4326, back.crs?.epsg)
    }

    @Test fun shapefileUtmPrjRoundTrip() {
        val utm = Crs.utm(38, true)
        val p = gf.createPoint(Coordinate(441265.0, 3686608.0))
        val files = ShapefileWriter.write(GeomKind.POINT, fields, listOf(Feature(1, p, mapOf("الاسم" to "x"))), utm)
        assertEquals(32638, ShapefileIO.read("t", files).crs?.epsg)
    }

    @Test fun shapefileLinesAndMultiPolygon() {
        val l = gf.createLineString(arrayOf(Coordinate(0.0, 0.0), Coordinate(1.0, 1.0)))
        val a = ShapefileIO.read("l", ShapefileWriter.write(GeomKind.LINE, fields, listOf(Feature(1, l, emptyMap())), Crs.WGS84))
        assertEquals(1, a.features.size)
        val mp: MultiPolygon = gf.createMultiPolygon(arrayOf(sq(0.0, 0.0, 1.0), sq(5.0, 5.0, 1.0)))
        val b = ShapefileIO.read("m", ShapefileWriter.write(GeomKind.POLYGON, fields, listOf(Feature(1, mp, emptyMap())), Crs.WGS84))
        assertEquals(2, b.features[0].geom!!.numGeometries)
    }

    @Test fun shortNamesUnique() {
        val n = ShapefileWriter.shortNames(listOf("abcdefghijkl", "abcdefghijkm", "x"))
        assertEquals(3, n.toSet().size)
        assertTrue(n.all { it.toByteArray().size <= 10 })
    }

    @Test fun csvExportHasBomAndCoords() {
        val p = gf.createPoint(Coordinate(44.4, 33.3))
        val t = String(TextExporters.csv(GeomKind.POINT, fields, listOf(Feature(1, p, mapOf("الاسم" to "a,b", "قيمة" to 1.5)))))
        assertTrue(t.startsWith("﻿"))
        assertTrue(t.contains("\"a,b\""))
        assertTrue(t.contains("33.3,44.4"))
    }

    @Test fun kmlIsParseableByOurReader() {
        val kml = TextExporters.kml("ط", fields, listOf(Feature(1, sq(44.0, 33.0, 0.01), mapOf("الاسم" to "م"))))
        val ls = com.fieldmap.gis.gis.KmlIO.parse(kml, "k")
        assertEquals(1, ls.size)
        assertEquals(GeomKind.POLYGON, ls[0].kind)
    }
}

class XlsxTest {
    private fun xlsx(): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            put("xl/sharedStrings.xml", "<sst><si><t>الاسم</t></si><si><t>latitude</t></si><si><t>longitude</t></si><si><t>بغداد</t></si></sst>")
            put("xl/worksheets/sheet1.xml", "<worksheet><sheetData>" +
                "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c><c r=\"C1\" t=\"s\"><v>2</v></c></row>" +
                "<row r=\"2\"><c r=\"A2\" t=\"s\"><v>3</v></c><c r=\"B2\"><v>33.3</v></c><c r=\"C2\"><v>44.4</v></c></row>" +
                "<row r=\"3\"><c r=\"A3\" t=\"inlineStr\"><is><t>نجف</t></is></c><c r=\"C3\"><v>44.3</v></c></row>" +
                "</sheetData></worksheet>")
        }
        return bos.toByteArray()
    }

    @Test fun readsPointsAndSkipsRowWithMissingLat() {
        val ls = XlsxIO.parse(xlsx(), "x")
        assertEquals(1, ls.size)
        assertEquals(1, ls[0].features.size)
        assertEquals("بغداد", ls[0].features[0].attrs["الاسم"])
        assertEquals(33.3, ls[0].features[0].geom!!.coordinate.y, 1e-9)
    }

    @Test fun importerRoutesXlsx() {
        assertEquals(1, Importer.parse(listOf(SourceFile("a.xlsx", xlsx()))).layers.size)
    }
}
