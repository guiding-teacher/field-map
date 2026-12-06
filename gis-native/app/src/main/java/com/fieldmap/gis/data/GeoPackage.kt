package com.fieldmap.gis.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import com.fieldmap.gis.domain.Feature
import com.fieldmap.gis.domain.FieldDef
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.domain.LayerInfo
import com.fieldmap.gis.domain.LogEntry
import com.fieldmap.gis.domain.ParsedLayer
import com.fieldmap.gis.gis.LayerBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.locationtech.jts.geom.Envelope
import java.io.Closeable
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * ملف المشروع = GeoPackage حقيقي (OGC) يفتح في QGIS مباشرة.
 * جداول التطبيق الإضافية تبدأ بـ msg_ ولا تؤثر على قراءة الملف في برامج أخرى.
 * الكتابات كلها داخل معاملات SQLite، فلا يفسد الإغلاق المفاجئ الملف.
 */
class GeoPackage private constructor(val file: File, private val db: SQLiteDatabase) : Closeable {

    companion object {
        const val APP_ID = 1196444487 // 'GPKG'
        private const val WGS84_WKT = "GEOGCS[\"WGS 84\",DATUM[\"WGS_1984\",SPHEROID[\"WGS 84\",6378137,298.257223563]],PRIMEM[\"Greenwich\",0],UNIT[\"degree\",0.0174532925199433]]"
        val PALETTE = listOf("#14B8A6", "#E11D48", "#2563EB", "#F59E0B", "#7C3AED", "#16A34A", "#EA580C", "#0891B2", "#DB2777", "#65A30D")

        fun open(file: File): GeoPackage {
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            val gp = GeoPackage(file, db)
            gp.init()
            return gp
        }

        private fun q(name: String) = "\"" + name.replace("\"", "\"\"") + "\""
        private fun now(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
    }

    private fun init() {
        val has = db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='gpkg_contents'", null).use { it.moveToFirst() }
        if (has) { ensureAppTables(); return }
        db.execSQL("PRAGMA application_id=$APP_ID")
        db.execSQL("PRAGMA user_version=10300")
        db.beginTransaction()
        try {
            db.execSQL("CREATE TABLE gpkg_spatial_ref_sys(srs_name TEXT NOT NULL, srs_id INTEGER PRIMARY KEY, organization TEXT NOT NULL, organization_coordsys_id INTEGER NOT NULL, definition TEXT NOT NULL, description TEXT)")
            db.execSQL("INSERT INTO gpkg_spatial_ref_sys VALUES('Undefined cartesian SRS',-1,'NONE',-1,'undefined','undefined cartesian coordinate reference system')")
            db.execSQL("INSERT INTO gpkg_spatial_ref_sys VALUES('Undefined geographic SRS',0,'NONE',0,'undefined','undefined geographic coordinate reference system')")
            db.execSQL("INSERT INTO gpkg_spatial_ref_sys VALUES('WGS 84 geodetic',4326,'EPSG',4326,'$WGS84_WKT','longitude/latitude coordinates in decimal degrees on the WGS 84 spheroid')")
            db.execSQL("CREATE TABLE gpkg_contents(table_name TEXT NOT NULL PRIMARY KEY, data_type TEXT NOT NULL, identifier TEXT UNIQUE, description TEXT DEFAULT '', last_change DATETIME NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')), min_x DOUBLE, min_y DOUBLE, max_x DOUBLE, max_y DOUBLE, srs_id INTEGER)")
            db.execSQL("CREATE TABLE gpkg_geometry_columns(table_name TEXT NOT NULL, column_name TEXT NOT NULL, geometry_type_name TEXT NOT NULL, srs_id INTEGER NOT NULL, z TINYINT NOT NULL, m TINYINT NOT NULL, CONSTRAINT pk_geom_cols PRIMARY KEY (table_name, column_name))")
            db.execSQL("CREATE TABLE gpkg_extensions(table_name TEXT, column_name TEXT, extension_name TEXT NOT NULL, definition TEXT NOT NULL, scope TEXT NOT NULL, UNIQUE(table_name, column_name, extension_name))")
            ensureAppTables()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun ensureAppTables() {
        db.execSQL("CREATE TABLE IF NOT EXISTS msg_meta(key TEXT PRIMARY KEY, value TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS msg_layers(table_name TEXT PRIMARY KEY, name TEXT NOT NULL, visible INTEGER NOT NULL DEFAULT 1, opacity REAL NOT NULL DEFAULT 0.8, color TEXT NOT NULL, ord INTEGER NOT NULL, source TEXT, crs_note TEXT, kind TEXT NOT NULL, fields_json TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS msg_log(id INTEGER PRIMARY KEY AUTOINCREMENT, ts TEXT NOT NULL, op TEXT NOT NULL, details TEXT)")
    }

    // ---------- بيانات وصفية وسجل ----------
    fun meta(key: String): String? = db.rawQuery("SELECT value FROM msg_meta WHERE key=?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }
    fun setMeta(key: String, value: String) { db.execSQL("INSERT OR REPLACE INTO msg_meta(key,value) VALUES(?,?)", arrayOf(key, value)) }

    fun log(op: String, details: String = "") { db.execSQL("INSERT INTO msg_log(ts,op,details) VALUES(?,?,?)", arrayOf(now(), op, details)) }
    fun logs(limit: Int = 200): List<LogEntry> =
        db.rawQuery("SELECT ts,op,details FROM msg_log ORDER BY id DESC LIMIT $limit", null).use { c ->
            val l = ArrayList<LogEntry>(); while (c.moveToNext()) l.add(LogEntry(c.getString(0), c.getString(1), c.getString(2) ?: "")); l
        }

    private fun nextTableId(): Int {
        val n = (meta("next_layer") ?: "1").toInt()
        setMeta("next_layer", (n + 1).toString())
        return n
    }

    private fun fieldsJson(f: List<FieldDef>) = JSONArray().also { a -> f.forEach { a.put(JSONObject().put("n", it.name).put("t", it.type.name)) } }.toString()
    private fun fieldsFrom(s: String): List<FieldDef> = JSONArray(s).let { a -> (0 until a.length()).map { FieldDef(a.getJSONObject(it).getString("n"), FieldType.valueOf(a.getJSONObject(it).getString("t"))) } }

    // ---------- الطبقات ----------
    fun layers(): List<LayerInfo> {
        val rows = ArrayList<Array<String?>>()
        db.rawQuery("SELECT table_name,name,visible,opacity,color,ord,source,crs_note,kind,fields_json FROM msg_layers ORDER BY ord", null).use { c ->
            while (c.moveToNext()) rows.add(Array(10) { c.getString(it) })
        }
        return rows.map { r ->
            val t = r[0]!!
            val cnt = db.rawQuery("SELECT COUNT(*) FROM ${q(t)}", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            val b = db.rawQuery("SELECT min_x,min_y,max_x,max_y FROM gpkg_contents WHERE table_name=?", arrayOf(t)).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) listOf(c.getDouble(0), c.getDouble(1), c.getDouble(2), c.getDouble(3)) else null
            }
            LayerInfo(t, r[1]!!, GeomKind.valueOf(r[8]!!), fieldsFrom(r[9]!!), cnt, r[2] == "1", r[3]!!.toDouble(), r[4]!!, r[5]!!.toInt(), r[6] ?: "", r[7] ?: "", b)
        }
    }

    private fun uniqueName(name: String): String {
        val taken = db.rawQuery("SELECT name FROM msg_layers", null).use { c -> val s = HashSet<String>(); while (c.moveToNext()) s.add(c.getString(0)); s }
        var cand = name.ifBlank { "طبقة" }
        var i = 2
        while (cand in taken) cand = "$name ($i)".also { i++ }
        return cand
    }

    /** يضيف طبقة (إحداثياتها WGS84 مسبقاً). معاملة واحدة: إما تكتمل كلها أو لا شيء */
    fun addLayer(p: ParsedLayer, nameOverride: String? = null): LayerInfo {
        val name = uniqueName(nameOverride ?: p.name)
        val names = LayerBuilder.uniqueNames(p.fields.map { it.name })
        val fields = p.fields.mapIndexed { i, f -> FieldDef(names[i], f.type) }
        var table = ""
        db.beginTransaction()
        try {
            table = "lyr_${nextTableId()}"
            val spatial = p.kind != GeomKind.NONE
            val cols = fields.joinToString("") { ", ${q(it.name)} ${it.type.sql}" }
            db.execSQL("CREATE TABLE ${q(table)}(fid INTEGER PRIMARY KEY AUTOINCREMENT${if (spatial) ", geom BLOB" else ""}$cols)")
            val insertCols = (if (spatial) listOf("fid", "geom") else listOf("fid")) + fields.map { it.name }
            val st = db.compileStatement("INSERT INTO ${q(table)}(${insertCols.joinToString(",") { q(it) }}) VALUES(${insertCols.joinToString(",") { "?" }})")
            val rtree = spatial && createRtree(table)
            val rt = if (rtree) db.compileStatement("INSERT INTO ${q("rtree_${table}_geom")}(id,minx,maxx,miny,maxy) VALUES(?,?,?,?,?)") else null
            val env = Envelope()
            p.features.forEachIndexed { i, f ->
                st.clearBindings()
                val fid = i + 1L
                st.bindLong(1, fid)
                var k = 2
                if (spatial) {
                    if (f.geom == null) st.bindNull(k) else st.bindBlob(k, GpkgGeom.encode(f.geom, 4326))
                    k++
                    f.geom?.takeIf { !it.isEmpty }?.envelopeInternal?.let { e ->
                        env.expandToInclude(e)
                        rt?.let { r -> r.clearBindings(); r.bindLong(1, fid); r.bindDouble(2, e.minX); r.bindDouble(3, e.maxX); r.bindDouble(4, e.minY); r.bindDouble(5, e.maxY); r.executeInsert() }
                    }
                }
                p.fields.forEachIndexed { j, fd -> bind(st, k + j, fields[j].type, f.attrs[fd.name]) }
                st.executeInsert()
            }
            val ord = db.rawQuery("SELECT COALESCE(MAX(ord),0)+1 FROM msg_layers", null).use { it.moveToFirst(); it.getInt(0) }
            val color = PALETTE[(ord - 1) % PALETTE.size]
            val cv = ContentValues()
            cv.put("table_name", table); cv.put("data_type", if (spatial) "features" else "attributes"); cv.put("identifier", name)
            cv.put("description", p.source); cv.put("last_change", now()); cv.put("srs_id", if (spatial) 4326 else 0)
            if (spatial && !env.isNull) { cv.put("min_x", env.minX); cv.put("min_y", env.minY); cv.put("max_x", env.maxX); cv.put("max_y", env.maxY) }
            db.insertOrThrow("gpkg_contents", null, cv)
            if (spatial) db.execSQL("INSERT INTO gpkg_geometry_columns VALUES(?,?,?,?,0,0)", arrayOf(table, "geom", "GEOMETRY", 4326))
            db.execSQL("INSERT INTO msg_layers(table_name,name,visible,opacity,color,ord,source,crs_note,kind,fields_json) VALUES(?,?,1,0.8,?,?,?,?,?,?)",
                arrayOf(table, name, color, ord, p.source, "WGS84 (EPSG:4326)", p.kind.name, fieldsJson(fields)))
            log("إضافة طبقة", "$name — ${p.features.size} معلم — المصدر: ${p.source}")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return layers().first { it.table == table }
    }

    private fun createRtree(table: String): Boolean = try {
        db.execSQL("CREATE VIRTUAL TABLE ${q("rtree_${table}_geom")} USING rtree(id, minx, maxx, miny, maxy)")
        db.execSQL("INSERT OR IGNORE INTO gpkg_extensions VALUES(?,?,?,?,?)", arrayOf(table, "geom", "gpkg_rtree_index", "http://www.geopackage.org/spec120/#extension_rtree", "write-only"))
        true
    } catch (e: Exception) { false }

    private fun bind(st: SQLiteStatement, idx: Int, type: FieldType, v: Any?) {
        when {
            v == null -> st.bindNull(idx)
            type == FieldType.INTEGER -> st.bindLong(idx, (v as Number).toLong())
            type == FieldType.REAL -> st.bindDouble(idx, (v as Number).toDouble())
            type == FieldType.BOOL -> st.bindLong(idx, if (v == true) 1 else 0)
            else -> st.bindString(idx, v.toString())
        }
    }

    fun features(table: String): List<Feature> {
        val info = layers().first { it.table == table }
        val out = ArrayList<Feature>(info.count)
        db.rawQuery("SELECT * FROM ${q(table)}", null).use { c ->
            val gi = c.getColumnIndex("geom")
            val idx = info.fields.map { it to c.getColumnIndex(it.name) }
            while (c.moveToNext()) {
                val m = LinkedHashMap<String, Any?>()
                for ((f, i) in idx) m[f.name] = readCell(c, i, f.type)
                out.add(Feature(c.getLong(c.getColumnIndexOrThrow("fid")), if (gi >= 0) GpkgGeom.decode(c.getBlob(gi)) else null, m))
            }
        }
        return out
    }

    private fun readCell(c: Cursor, i: Int, t: FieldType): Any? = if (i < 0 || c.isNull(i)) null else when (t) {
        FieldType.INTEGER -> c.getLong(i)
        FieldType.REAL -> c.getDouble(i)
        FieldType.BOOL -> c.getInt(i) != 0
        else -> c.getString(i)
    }

    fun updateLayer(table: String, name: String? = null, visible: Boolean? = null, opacity: Double? = null, color: String? = null) {
        val cv = ContentValues()
        name?.let { cv.put("name", uniqueNameExcept(it, table)) }
        visible?.let { cv.put("visible", if (it) 1 else 0) }
        opacity?.let { cv.put("opacity", it.coerceIn(0.0, 1.0)) }
        color?.let { cv.put("color", it) }
        if (cv.size() == 0) return
        db.beginTransaction()
        try {
            db.update("msg_layers", cv, "table_name=?", arrayOf(table))
            cv.getAsString("name")?.let { db.execSQL("UPDATE gpkg_contents SET identifier=? WHERE table_name=?", arrayOf(it, table)); log("إعادة تسمية طبقة", it) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun uniqueNameExcept(name: String, table: String): String {
        val taken = db.rawQuery("SELECT name FROM msg_layers WHERE table_name<>?", arrayOf(table)).use { c -> val s = HashSet<String>(); while (c.moveToNext()) s.add(c.getString(0)); s }
        var cand = name.ifBlank { "طبقة" }
        var i = 2
        while (cand in taken) cand = "$name ($i)".also { i++ }
        return cand
    }

    /** يبدل ترتيب طبقتين متجاورتين (اتجاه = -1 للأعلى، +1 للأسفل في قائمة الرسم) */
    fun moveLayer(table: String, dir: Int) {
        val l = layers()
        val i = l.indexOfFirst { it.table == table }
        val j = i + dir
        if (i < 0 || j !in l.indices) return
        db.beginTransaction()
        try {
            db.execSQL("UPDATE msg_layers SET ord=? WHERE table_name=?", arrayOf(l[j].order, l[i].table))
            db.execSQL("UPDATE msg_layers SET ord=? WHERE table_name=?", arrayOf(l[i].order, l[j].table))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun deleteLayer(table: String) {
        val name = layers().firstOrNull { it.table == table }?.name ?: return
        db.beginTransaction()
        try {
            db.execSQL("DROP TABLE IF EXISTS ${q("rtree_${table}_geom")}")
            db.execSQL("DROP TABLE IF EXISTS ${q(table)}")
            for (t in listOf("gpkg_contents", "gpkg_geometry_columns", "gpkg_extensions", "msg_layers")) db.execSQL("DELETE FROM $t WHERE table_name=?", arrayOf(table))
            log("حذف طبقة", name)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun duplicateLayer(table: String): LayerInfo {
        val info = layers().first { it.table == table }
        val p = ParsedLayer(info.name + " (نسخة)", info.kind, info.fields, features(table), null, info.source)
        return addLayer(p)
    }

    /** يفرغ أي سجل معلق في الملف الرئيسي ليصبح الملف وحده كاملاً قبل النسخ والتصدير */
    fun flush() { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }

    override fun close() { if (db.isOpen) db.close() }
}
