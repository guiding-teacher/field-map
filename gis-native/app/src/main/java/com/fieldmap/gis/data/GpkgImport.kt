package com.fieldmap.gis.data

import android.database.sqlite.SQLiteDatabase
import com.fieldmap.gis.domain.ParsedLayer
import com.fieldmap.gis.gis.Crs
import com.fieldmap.gis.gis.LayerBuilder
import com.fieldmap.gis.gis.RawFeature
import java.io.File

/** استيراد طبقات من ملف GeoPackage خارجي (قراءة فقط) */
object GpkgImport {
    fun read(bytes: ByteArray, baseName: String, cacheDir: File): List<ParsedLayer> {
        val f = File.createTempFile("imp", ".gpkg", cacheDir)
        try {
            f.writeBytes(bytes)
            val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
            try { return readDb(db, baseName) } finally { db.close() }
        } finally { f.delete() }
    }

    private fun readDb(db: SQLiteDatabase, baseName: String): List<ParsedLayer> {
        val tables = ArrayList<Triple<String, String, Int>>() // الجدول، الاسم، srs
        db.rawQuery("SELECT table_name, COALESCE(identifier, table_name), COALESCE(srs_id, 0) FROM gpkg_contents WHERE data_type IN ('features','attributes')", null).use { c ->
            while (c.moveToNext()) tables.add(Triple(c.getString(0), c.getString(1), c.getInt(2)))
        }
        if (tables.isEmpty()) throw IllegalArgumentException("لا توجد طبقات معالم داخل ملف GeoPackage")
        val out = ArrayList<ParsedLayer>()
        for ((t, name, srs) in tables) {
            val geomCol = db.rawQuery("SELECT column_name FROM gpkg_geometry_columns WHERE table_name=?", arrayOf(t)).use { if (it.moveToFirst()) it.getString(0) else null }
            val crs: Crs.Def? = if (geomCol == null) Crs.WGS84 else db.rawQuery("SELECT organization, organization_coordsys_id FROM gpkg_spatial_ref_sys WHERE srs_id=?", arrayOf(srs.toString())).use { c ->
                if (c.moveToFirst() && c.getString(0).equals("EPSG", true)) Crs.byEpsg(c.getInt(1)) else null
            }
            val pk = HashSet<String>()
            db.rawQuery("PRAGMA table_info(\"${t.replace("\"", "\"\"")}\")", null).use { c -> while (c.moveToNext()) if (c.getInt(5) > 0) pk.add(c.getString(1)) }
            val raw = ArrayList<RawFeature>()
            db.rawQuery("SELECT * FROM \"${t.replace("\"", "\"\"")}\"", null).use { c ->
                while (c.moveToNext()) {
                    val m = LinkedHashMap<String, Any?>()
                    var g: org.locationtech.jts.geom.Geometry? = null
                    for (i in 0 until c.columnCount) {
                        val cn = c.getColumnName(i)
                        if (cn == geomCol) { g = try { GpkgGeom.decode(c.getBlob(i)) } catch (e: Exception) { null }; continue }
                        if (cn in pk) continue
                        m[cn] = when (c.getType(i)) {
                            android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                            android.database.Cursor.FIELD_TYPE_NULL -> null
                            android.database.Cursor.FIELD_TYPE_BLOB -> null
                            else -> c.getString(i)
                        }
                    }
                    raw.add(RawFeature(g, m))
                }
            }
            out += LayerBuilder.build(if (name.isBlank()) baseName else name, "GeoPackage", crs, raw)
        }
        return out
    }
}
