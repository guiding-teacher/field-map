package com.fieldmap.gis.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fieldmap.gis.data.GeoPackage
import com.fieldmap.gis.data.ProjectStore
import com.fieldmap.gis.domain.Feature
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.domain.LayerInfo
import com.fieldmap.gis.domain.LogEntry
import com.fieldmap.gis.domain.ParsedLayer
import com.fieldmap.gis.domain.ProjectMeta
import com.fieldmap.gis.domain.FieldDef
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.gis.Crs
import com.fieldmap.gis.gis.Expr
import com.fieldmap.gis.gis.Geo
import com.fieldmap.gis.gis.GeomEdit
import com.fieldmap.gis.gis.RowContext
import com.fieldmap.gis.gis.ShapefileWriter
import com.fieldmap.gis.gis.TextExporters
import com.fieldmap.gis.gis.GeoJsonIO
import com.fieldmap.gis.gis.Importer
import com.fieldmap.gis.gis.LayerBuilder
import com.fieldmap.gis.gis.RawFeature
import com.fieldmap.gis.gis.SourceFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors

data class ImportItem(val layer: ParsedLayer, val name: String, val crs: Crs.Def?, val include: Boolean = true)
data class ExportRequest(val fileName: String, val mime: String, val writer: (OutputStream) -> Unit)

/** يحول قيمة إلى نوع الحقل؛ null إن تعذر */
fun convertValue(type: FieldType, v: Any?): Any? {
    if (v == null) return null
    if (v is String && v.isBlank()) return null
    return when (type) {
        FieldType.INTEGER -> (v as? Number)?.toDouble()?.let { Math.round(it) } ?: v.toString().trim().toLongOrNull() ?: v.toString().trim().replace(',', '.').toDoubleOrNull()?.let { Math.round(it) }
        FieldType.REAL -> (v as? Number)?.toDouble() ?: v.toString().trim().replace(',', '.').toDoubleOrNull()
        FieldType.BOOL -> if (v is Boolean) v else if (v is Number) v.toDouble() != 0.0 else v.toString().lowercase().let { if (it in setOf("true", "1", "نعم", "yes")) true else if (it in setOf("false", "0", "لا", "no")) false else null }
        else -> if (v is Double && v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    }
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = ProjectStore(File(app.filesDir, "projects"))
    private val prefs = app.getSharedPreferences("massah", 0)
    /** خيط واحد لكل عمليات قاعدة البيانات لتجنب التعارض */
    private val io: CoroutineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var gp: GeoPackage? = null

    var projects by mutableStateOf(listOf<ProjectMeta>())
    var current by mutableStateOf<ProjectMeta?>(null)
    var layers by mutableStateOf(listOf<LayerInfo>())
    var geojson by mutableStateOf(mapOf<String, String>())
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)
    var importItems by mutableStateOf<List<ImportItem>?>(null)
    var importErrors by mutableStateOf(listOf<String>())
    var logs by mutableStateOf<List<LogEntry>?>(null)
    var tableLayer by mutableStateOf<LayerInfo?>(null)
    var exportRequest by mutableStateOf<ExportRequest?>(null)
    var zoomTo by mutableStateOf<List<Double>?>(null)
    var basemap by mutableStateOf(prefs.getString("basemap", "osm") ?: "osm")

    init {
        refreshProjects()
        // استعادة آخر جلسة بعد الإغلاق (حتى لو كان مفاجئاً)
        prefs.getString("last_project", null)?.let { id -> if (store.get(id) != null) openProject(id) }
    }

    fun savedCamera(): DoubleArray? = if (prefs.contains("cam_lat")) doubleArrayOf(prefs.getFloat("cam_lat", 0f).toDouble(), prefs.getFloat("cam_lng", 0f).toDouble(), prefs.getFloat("cam_zoom", 5f).toDouble()) else null
    fun saveCamera(lat: Double, lng: Double, zoom: Double) { prefs.edit().putFloat("cam_lat", lat.toFloat()).putFloat("cam_lng", lng.toFloat()).putFloat("cam_zoom", zoom.toFloat()).apply() }
    fun chooseBasemap(b: String) { basemap = b; prefs.edit().putString("basemap", b).apply() }

    private fun work(label: String? = null, block: suspend () -> Unit) {
        viewModelScope.launch(io) {
            if (label != null) withContext(Dispatchers.Main) { busy = label }
            try { block() } catch (e: Throwable) {
                withContext(Dispatchers.Main) { message = "⚠️ ${e.message ?: e.javaClass.simpleName}" }
            } finally { withContext(Dispatchers.Main) { busy = null } }
        }
    }

    private fun refreshProjects() { projects = store.list() }

    // ---------- المشاريع ----------
    fun createProject(name: String) = work {
        val m = store.create(name)
        withContext(Dispatchers.Main) { refreshProjects() }
        openNow(m.id)
    }

    fun openProject(id: String) = work("جاري فتح المشروع…") { openNow(id) }

    private suspend fun openNow(id: String) {
        gp?.close(); cache.clear(); undoStack.clear(); redoStack.clear()
        withContext(Dispatchers.Main) { editTable = null; selection = emptyList(); tableLayer = null; undoCount = 0; redoCount = 0 }
        val g = GeoPackage.open(store.gpkgFile(id))
        gp = g
        val ls = g.layers()
        val data = HashMap<String, String>()
        for (l in ls) if (l.kind != GeomKind.NONE) data[l.table] = GeoJsonIO.write(g.features(l.table), l.fields)
        store.touch(id)
        prefs.edit().putString("last_project", id).apply()
        withContext(Dispatchers.Main) {
            current = store.get(id); layers = ls; geojson = data; refreshProjects()
            zoomTo = unionBounds(ls)
        }
    }

    fun closeProject() = work {
        gp?.close(); gp = null
        prefs.edit().remove("last_project").apply()
        withContext(Dispatchers.Main) { current = null; layers = emptyList(); geojson = emptyMap(); refreshProjects() }
    }

    fun renameProject(id: String, name: String) = work { store.rename(id, name); withContext(Dispatchers.Main) { refreshProjects(); if (current?.id == id) current = store.get(id) } }

    /** حفظ باسم آخر / نسخ المشروع */
    fun duplicateProject(id: String, name: String) = work("جاري النسخ…") {
        if (current?.id == id) gp?.flush()
        store.duplicate(id, name)
        withContext(Dispatchers.Main) { refreshProjects(); message = "✅ تم النسخ" }
    }

    fun deleteProject(id: String) = work {
        if (current?.id == id) { gp?.close(); gp = null; withContext(Dispatchers.Main) { current = null; layers = emptyList(); geojson = emptyMap() } }
        store.delete(id)
        withContext(Dispatchers.Main) { refreshProjects() }
    }

    fun exportProject(id: String) {
        val meta = store.get(id) ?: return
        work { if (current?.id == id) gp?.flush()
            withContext(Dispatchers.Main) { exportRequest = ExportRequest("${safe(meta.name)}.gpkg", "application/geopackage+sqlite3") { out -> store.gpkgFile(id).inputStream().use { it.copyTo(out) } } } }
    }

    private fun safe(n: String) = n.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    // ---------- الاستيراد ----------
    fun readUris(uris: List<Uri>): List<SourceFile> {
        val cr = getApplication<Application>().contentResolver
        return uris.mapNotNull { u ->
            val name = cr.query(u, null, null, null, null)?.use { c -> val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else null } ?: u.lastPathSegment ?: "file"
            cr.openInputStream(u)?.use { SourceFile(name, it.readBytes()) }
        }
    }

    fun inspectImport(uris: List<Uri>) = work("جاري قراءة الملفات…") {
        val out = Importer.parse(readUris(uris), getApplication<Application>().cacheDir)
        withContext(Dispatchers.Main) {
            importErrors = out.errors
            importItems = out.layers.map { ImportItem(it, it.name, it.crs) }
            if (out.layers.isEmpty() && out.errors.isEmpty()) message = "لا توجد بيانات في الملفات المختارة"
        }
    }

    fun updateImportItem(i: Int, item: ImportItem) { importItems = importItems?.toMutableList()?.also { it[i] = item } }
    fun cancelImport() { importItems = null; importErrors = emptyList() }

    fun confirmImport() {
        val items = importItems ?: return
        if (items.any { it.include && it.crs == null }) { message = "اختر نظام الإحداثيات للطبقات المعلّمة بالأحمر — لا يتم التخمين"; return }
        work("جاري الإضافة…") {
            val g = gp ?: return@work
            val added = ArrayList<LayerInfo>()
            val errors = ArrayList<String>()
            for (it in items.filter { x -> x.include }) {
                try {
                    val p = Importer.toWgs84(it.layer, it.crs!!)
                    val info = g.addLayer(p, it.name)
                    added.add(info)
                    val json = GeoJsonIO.write(g.features(info.table), info.fields)
                    withContext(Dispatchers.Main) { if (info.kind != GeomKind.NONE) geojson = geojson + (info.table to json) }
                } catch (e: Exception) { errors.add("${it.name}: ${e.message}") }
            }
            val all = g.layers()
            withContext(Dispatchers.Main) {
                layers = all; importItems = null; importErrors = emptyList()
                zoomTo = unionBounds(added)
                message = if (errors.isEmpty()) "✅ أضيفت ${added.size} طبقة" else "⚠️ " + errors.joinToString("\n")
                if (added.any { it.count > 50000 }) message += "\nطبقة كبيرة: قد يبطؤ العرض (تحسين البلاطات في المرحلة C)"
            }
            store.touch(current!!.id)
        }
    }

    private fun unionBounds(ls: List<LayerInfo>): List<Double>? {
        val b = ls.mapNotNull { it.bounds }
        if (b.isEmpty()) return null
        return listOf(b.minOf { it[0] }, b.minOf { it[1] }, b.maxOf { it[2] }, b.maxOf { it[3] })
    }

    // ---------- الطبقات ----------
    private fun mutate(op: (GeoPackage) -> Unit) = work {
        val g = gp ?: return@work
        op(g)
        val ls = g.layers()
        withContext(Dispatchers.Main) { layers = ls; geojson = geojson.filterKeys { k -> ls.any { it.table == k } } }
        current?.let { store.touch(it.id) }
    }

    fun setVisible(t: String, v: Boolean) = mutate { it.updateLayer(t, visible = v) }
    fun setOpacity(t: String, v: Double) = mutate { it.updateLayer(t, opacity = v) }
    fun setColor(t: String, c: String) = mutate { it.updateLayer(t, color = c) }
    fun renameLayer(t: String, n: String) = mutate { it.updateLayer(t, name = n) }
    fun moveLayer(t: String, dir: Int) = mutate { it.moveLayer(t, dir) }
    fun deleteLayer(t: String) { if (editTable == t) stopEditing(); cache.remove(t); undoStack.removeAll { it.table == t }; redoStack.removeAll { it.table == t }; undoCount = undoStack.size; redoCount = redoStack.size; mutate { it.deleteLayer(t) } }
    fun duplicateLayer(t: String) = work("جاري النسخ…") {
        val g = gp ?: return@work
        val info = g.duplicateLayer(t)
        val json = if (info.kind != GeomKind.NONE) GeoJsonIO.write(g.features(info.table), info.fields) else null
        val ls = g.layers()
        withContext(Dispatchers.Main) { layers = ls; if (json != null) geojson = geojson + (info.table to json) }
    }

    fun zoomToLayer(l: LayerInfo) { zoomTo = l.bounds?.let { if (it[0] == it[2] && it[1] == it[3]) listOf(it[0] - 0.002, it[1] - 0.002, it[2] + 0.002, it[3] + 0.002) else it } }

    fun showTable(l: LayerInfo) = work("جاري تحميل الجدول…") { loadCache(l.table); withContext(Dispatchers.Main) { tableLayer = l; editVersion++ } }

    fun showLogs() = work { val l = gp?.logs() ?: return@work; withContext(Dispatchers.Main) { logs = l } }

    fun completeExport(uri: Uri?) {
        val req = exportRequest ?: return
        exportRequest = null
        if (uri == null) return
        work {
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use { req.writer(it) }
            withContext(Dispatchers.Main) { message = "✅ تم الحفظ" }
        }
    }

    /** يحفظ نتيجة القياس كطبقة جديدة بخصائص الطول والمساحة */
    fun saveMeasurement(pts: List<Coordinate>, area: Boolean, length: Double, areaM2: Double) = work {
        val gf = GeometryFactory()
        val geom: Geometry = if (area) gf.createPolygon((pts + pts.first()).toTypedArray()) else gf.createLineString(pts.toTypedArray())
        val attrs = linkedMapOf<String, Any?>("name" to if (area) "مضلع قياس" else "خط قياس", "length_m" to length)
        if (area) attrs["area_m2"] = areaM2
        val p = LayerBuilder.build(if (area) "قياس مساحة" else "قياس مسافة", "قياس", Crs.WGS84, listOf(RawFeature(geom, attrs))).first()
        val g = gp ?: return@work
        val info = g.addLayer(p)
        val json = GeoJsonIO.write(g.features(info.table), info.fields)
        val ls = g.layers()
        withContext(Dispatchers.Main) { layers = ls; geojson = geojson + (info.table to json); message = "✅ حُفظ في طبقة «${info.name}»" }
    }

    // ====================== التحرير ======================
    var editTable by mutableStateOf<String?>(null)
    var selection by mutableStateOf(listOf<Long>())
    var selVertex by mutableStateOf<GeomEdit.VRef?>(null)
    var multiSelect by mutableStateOf(false)
    var editVersion by mutableIntStateOf(0)
    var undoCount by mutableIntStateOf(0)
    var redoCount by mutableIntStateOf(0)
    var attrFeature by mutableStateOf<Feature?>(null)
    var showCreateLayer by mutableStateOf(false)
    var exportDialogLayer by mutableStateOf<LayerInfo?>(null)
    var snapOn by mutableStateOf(false)
    var snapTol by mutableStateOf(5.0)

    private val gf = GeometryFactory()
    private val cache = HashMap<String, MutableList<Feature>>()
    private class Step(val table: String, val removed: List<Feature>, val added: List<Feature>)
    private val undoStack = ArrayList<Step>()
    private val redoStack = ArrayList<Step>()

    fun featuresOf(t: String): List<Feature> = cache[t] ?: emptyList()
    fun selectedFeatures(): List<Feature> { val t = editTable ?: return emptyList(); val s = selection.toSet(); return featuresOf(t).filter { it.id in s } }
    private fun loadCache(t: String) { if (!cache.containsKey(t)) cache[t] = gp!!.features(t).toMutableList() }
    private fun info(t: String) = layers.first { it.table == t }
    private fun say(m: String) { message = m }

    fun startEditing(t: String) = work("جاري تجهيز التحرير…") {
        loadCache(t)
        withContext(Dispatchers.Main) { editTable = t; selection = emptyList(); selVertex = null; editVersion++ }
    }

    /** من الجدول: يحدد السجلات على الخريطة ويكبّر إليها */
    fun selectOnMap(t: String, ids: List<Long>) = work {
        loadCache(t)
        val set = ids.toSet()
        val env = org.locationtech.jts.geom.Envelope()
        featuresOf(t).filter { it.id in set }.forEach { f -> f.geom?.let { env.expandToInclude(it.envelopeInternal) } }
        withContext(Dispatchers.Main) {
            editTable = t; selection = ids; selVertex = null; tableLayer = null; editVersion++
            layers = layers.map { if (it.table == t) it.copy(visible = true) else it }
            if (!env.isNull) zoomTo = listOf(env.minX, env.minY, env.maxX, env.maxY)
        }
        gp?.updateLayer(t, visible = true)
    }

    fun stopEditing() { editTable = null; selection = emptyList(); selVertex = null }

    fun select(ids: List<Long>) { selection = ids; selVertex = null }

    fun warmSnapCaches() = work { layers.filter { it.visible && it.kind != GeomKind.NONE && it.count <= 50000 }.forEach { loadCache(it.table) } }

    /** أقرب رأس ضمن [tolM] متراً في الطبقات المرئية المحملة */
    fun snapPoint(c: Coordinate): Coordinate? {
        val tolDeg = snapTol / 111000.0 * 2
        val env = org.locationtech.jts.geom.Envelope(c.x - tolDeg, c.x + tolDeg, c.y - tolDeg, c.y + tolDeg)
        val cands = ArrayList<Coordinate>()
        for (l in layers) {
            if (!l.visible) continue
            val list = cache[l.table] ?: continue
            for (f in list) { val g = f.geom ?: continue; if (g.envelopeInternal.intersects(env)) for (q in g.coordinates) cands.add(q) }
        }
        return GeomEdit.snap(c, cands, snapTol)
    }

    private suspend fun commit(t: String, removed: List<Feature>, added: List<Feature>, record: Boolean = true): List<Feature> {
        val g = gp ?: return emptyList()
        loadCache(t)
        val saved = g.applyEdit(t, removed.map { it.id }, added)
        val list = cache[t]!!
        val gone = removed.map { it.id }.toSet() + saved.map { it.id }
        list.removeAll { it.id in gone }
        list.addAll(saved)
        list.sortBy { it.id }
        if (record) { undoStack.add(Step(t, removed, saved)); if (undoStack.size > 200) undoStack.removeAt(0); redoStack.clear() }
        val ls = g.layers()
        val inf = ls.first { it.table == t }
        val json = if (inf.kind != GeomKind.NONE) GeoJsonIO.write(list, inf.fields) else null
        current?.let { store.touch(it.id) }
        withContext(Dispatchers.Main) {
            layers = ls; if (json != null) geojson = geojson + (t to json)
            undoCount = undoStack.size; redoCount = redoStack.size; editVersion++
        }
        return saved
    }

    private fun defaults(t: String): Map<String, Any?> {
        val inf = info(t)
        val m = LinkedHashMap<String, Any?>()
        for (f in inf.fields) m[f.name] = null
        inf.fields.firstOrNull { it.type == FieldType.TEXT && (it.name.lowercase() in setOf("name", "الاسم", "اسم")) }?.let { m[it.name] = "${inf.name} ${inf.count + 1}" }
        return m
    }

    fun addFeature(t: String, geom: Geometry, openAttrs: Boolean = true) = work {
        val saved = commit(t, emptyList(), listOf(Feature(0, geom, defaults(t))))
        withContext(Dispatchers.Main) { selection = saved.map { it.id }; selVertex = null; if (openAttrs && info(t).fields.isNotEmpty() && info(t).kind != GeomKind.POINT) attrFeature = saved.firstOrNull() }
    }

    private suspend fun replace(t: String, old: Feature, geom: Geometry?, attrs: Map<String, Any?> = old.attrs) {
        if (geom == null) commit(t, listOf(old), emptyList()) else commit(t, listOf(old), listOf(Feature(old.id, geom, attrs)))
    }

    fun deleteSelected() = work {
        val t = editTable ?: return@work
        val s = selectedFeatures(); if (s.isEmpty()) return@work
        commit(t, s, emptyList())
        withContext(Dispatchers.Main) { selection = emptyList(); selVertex = null; message = "🗑 حُذف ${s.size} معلم (يمكن التراجع)" }
    }

    fun copySelected() = work {
        val t = editTable ?: return@work
        val s = selectedFeatures().filter { it.geom != null }; if (s.isEmpty()) return@work
        val saved = commit(t, emptyList(), s.map { Feature(0, it.geom!!.copy(), it.attrs) })
        withContext(Dispatchers.Main) { selection = saved.map { it.id }; message = "⧉ نُسخ ${saved.size} (انقلها إلى مكان جديد)" }
    }

    fun moveSelectedTo(c: Coordinate) = work {
        val t = editTable ?: return@work
        val s = selectedFeatures().filter { it.geom != null }; if (s.isEmpty()) return@work
        val env = org.locationtech.jts.geom.Envelope(); s.forEach { env.expandToInclude(it.geom!!.envelopeInternal) }
        val ctr = env.centre(); val dx = c.x - ctr.x; val dy = c.y - ctr.y
        commit(t, s, s.map { Feature(it.id, GeomEdit.translate(it.geom!!, dx, dy), it.attrs) })
    }

    private fun single(): Feature? = selectedFeatures().singleOrNull()

    fun moveVertexTo(c: Coordinate) = work {
        val t = editTable ?: return@work; val f = single() ?: return@work; val v = selVertex ?: return@work
        replace(t, f, GeomEdit.moveVertex(f.geom ?: return@work, v, c))
    }

    fun insertVertexAt(c: Coordinate) = work {
        val t = editTable ?: return@work; val f = single() ?: return@work
        replace(t, f, GeomEdit.insertVertex(f.geom ?: return@work, c))
    }

    fun deleteVertex() = work {
        val t = editTable ?: return@work; val f = single() ?: return@work; val v = selVertex ?: return@work
        val ng = GeomEdit.deleteVertex(f.geom ?: return@work, v)
        replace(t, f, ng)
        withContext(Dispatchers.Main) { selVertex = null; if (ng == null) { selection = emptyList(); message = "حُذف الشكل لعدم بقاء رؤوس كافية" } }
    }

    /** عمليات على المحدد: merge subtract intersect explode fix buffer */
    fun runOp(name: String, arg: Double = 0.0) = work("جاري التنفيذ…") {
        val t = editTable ?: return@work
        val inf = info(t)
        val sel = selectedFeatures().filter { it.geom != null }
        if (sel.isEmpty()) { say("حدد معلماً أولاً"); return@work }
        fun pickNew(saved: List<Feature>) { selection = saved.map { it.id }; selVertex = null }
        when (name) {
            "merge" -> {
                if (sel.size < 2) { say("حدد معلمين أو أكثر للدمج"); return@work }
                val g = GeomEdit.coerce(inf.kind, GeomEdit.merge(inf.kind, sel.map { it.geom!! }))
                if (g == null) { say("تعذر الدمج"); return@work }
                pickNew(commit(t, sel, listOf(Feature(0, g, sel[0].attrs))))
            }
            "subtract" -> {
                if (sel.size < 2 || inf.kind != GeomKind.POLYGON) { say("للمضلعات: حدد المضلع الأساس أولاً ثم ما يُطرح منه"); return@work }
                val d = GeomEdit.coerce(inf.kind, GeomEdit.subtract(sel[0].geom!!, sel.drop(1).map { it.geom!! }))
                replace(t, sel[0], d)
                if (d == null) say("لم تبق مساحة بعد الطرح — حُذف المعلم")
            }
            "intersect" -> {
                if (sel.size < 2 || inf.kind != GeomKind.POLYGON) { say("حدد مضلعين أو أكثر"); return@work }
                val g = GeomEdit.coerce(inf.kind, GeomEdit.intersect(sel.map { it.geom!! }))
                if (g == null) { say("لا يوجد تقاطع بين المحددات"); return@work }
                pickNew(commit(t, sel, listOf(Feature(0, g, sel[0].attrs))))
            }
            "explode" -> {
                val news = sel.flatMap { f -> GeomEdit.explode(f.geom!!).map { Feature(0, it, f.attrs) } }
                if (news.size <= sel.size) { say("لا توجد أجزاء متعددة لفصلها"); return@work }
                pickNew(commit(t, sel, news))
            }
            "fix" -> {
                val bad = sel.filter { GeomEdit.validity(it.geom!!) != null }
                if (bad.isEmpty()) { say("✅ كل الهندسات المحددة صالحة"); return@work }
                commit(t, bad, bad.map { Feature(it.id, GeomEdit.coerce(inf.kind, GeomEdit.fix(it.geom!!)) ?: it.geom, it.attrs) })
                say("✅ أُصلحت ${bad.size} هندسة")
            }
            "buffer" -> {
                if (arg <= 0) { say("مسافة غير صالحة"); return@work }
                val target = layers.firstOrNull { it.kind == GeomKind.POLYGON && it.name == "الحرم" }
                    ?: gp!!.addLayer(ParsedLayer("الحرم", GeomKind.POLYGON, listOf(FieldDef("المصدر", FieldType.TEXT), FieldDef("المسافة_م", FieldType.REAL)), emptyList(), Crs.WGS84, "عملية حرم")).also {
                        val ls = gp!!.layers(); withContext(Dispatchers.Main) { layers = ls }
                    }
                val src = inf.fields.firstOrNull { it.type == FieldType.TEXT }?.name
                val news = sel.map { f -> Feature(0, GeomEdit.coerce(GeomKind.POLYGON, GeomEdit.bufferMeters(f.geom!!, arg)) ?: f.geom!!, mapOf("المصدر" to (src?.let { f.attrs[it]?.toString() } ?: "#${f.id}"), "المسافة_م" to arg)) }
                commit(target.table, emptyList(), news)
                gp?.log("حرم", "${inf.name}: ${sel.size} معلم، $arg م")
                say("✅ أُنشئ الحرم في طبقة «الحرم»")
            }
        }
    }

    /** يطبق شكلاً مرسوماً على المحدد: split (خط) أو erase (مضلع) */
    fun applyShape(op: String, pts: List<Coordinate>) = work {
        val t = editTable ?: return@work
        val inf = info(t)
        val sel = selectedFeatures().filter { it.geom != null }
        if (sel.isEmpty()) { say("حدد المعالم قبل الرسم"); return@work }
        val removed = ArrayList<Feature>(); val added = ArrayList<Feature>()
        for (f in sel) {
            if (op == "split") {
                val parts = GeomEdit.split(f.geom!!, gf.createLineString(pts.toTypedArray())).mapNotNull { GeomEdit.coerce(inf.kind, it) }
                if (parts.size > 1) { removed.add(f); parts.forEachIndexed { i, p -> added.add(Feature(0, p, f.attrs.mapValues { (k, v) -> if (i > 0 && v == null) null else v })) } }
            } else {
                val d = GeomEdit.coerce(inf.kind, f.geom!!.difference(gf.createPolygon((pts + pts.first()).toTypedArray())))
                if (d == null || d.compareTo(f.geom) != 0) { removed.add(f); if (d != null) added.add(Feature(f.id, d, f.attrs)) }
            }
        }
        if (removed.isEmpty()) { say("لم يتغير شيء — تأكد أن الشكل المرسوم يقطع المعلم المحدد"); return@work }
        val saved = commit(t, removed, added)
        withContext(Dispatchers.Main) { selection = saved.map { it.id }; message = "✅ تمت العملية" }
    }

    // ---------- الخصائص والجدول ----------
    fun saveAttrs(f: Feature, attrs: Map<String, Any?>) = work { replace(editTable ?: tableLayer?.table ?: return@work, f, f.geom, attrs) }

    fun setCell(t: String, fid: Long, field: String, text: String?) = work {
        loadCache(t)
        val f = featuresOf(t).firstOrNull { it.id == fid } ?: return@work
        val type = info(t).fields.first { it.name == field }.type
        val v = convertValue(type, text)
        if (text != null && text.isNotBlank() && v == null) { say("⚠️ القيمة لا تناسب نوع الحقل"); return@work }
        replace(t, f, f.geom, f.attrs + (field to v))
    }

    fun addRecord(t: String) = work { loadCache(t); commit(t, emptyList(), listOf(Feature(0, null, defaults(t)))) }

    fun deleteRecords(t: String, ids: Set<Long>) = work {
        loadCache(t)
        val rm = featuresOf(t).filter { it.id in ids }; if (rm.isEmpty()) return@work
        commit(t, rm, emptyList())
        withContext(Dispatchers.Main) { selection = selection.filter { it !in ids }; message = "🗑 حُذف ${rm.size} سجل" }
    }

    private suspend fun reload(t: String) {
        val g = gp ?: return
        cache.remove(t); undoStack.removeAll { it.table == t }; redoStack.removeAll { it.table == t }
        loadCache(t)
        val ls = g.layers(); val inf = ls.first { it.table == t }
        val json = if (inf.kind != GeomKind.NONE) GeoJsonIO.write(featuresOf(t), inf.fields) else null
        withContext(Dispatchers.Main) {
            layers = ls; if (json != null) geojson = geojson + (t to json)
            undoCount = undoStack.size; redoCount = redoStack.size; editVersion++
            if (tableLayer?.table == t) tableLayer = inf
        }
    }

    fun addField(t: String, name: String, type: FieldType) = work { gp!!.addField(t, FieldDef(name, type)); reload(t) }
    fun deleteField(t: String, name: String) = work { gp!!.deleteField(t, name); reload(t) }
    fun renameField(t: String, old: String, new: String) = work { gp!!.renameField(t, old, new); reload(t) }
    fun changeFieldType(t: String, name: String, type: FieldType) = work {
        val lost = gp!!.changeFieldType(t, name, type); reload(t)
        if (lost > 0) say("⚠️ $lost قيمة لم تتحول وأصبحت فارغة")
    }

    /** حاسبة الحقول: تعبير آمن يُحسب لكل معلم، وتُنشأ الخانة إن لم توجد */
    fun calcField(t: String, field: String, type: FieldType, expr: String) = work("جاري الحساب…") {
        val fn = try { Expr.compile(expr) } catch (e: Exception) { say("⚠️ ${e.message}"); return@work }
        if (info(t).fields.none { it.name == field }) { gp!!.addField(t, FieldDef(field, type)); reload(t) }
        val ftype = info(t).fields.first { it.name == field }.type
        loadCache(t)
        val old = featuresOf(t).toList()
        var bad = 0
        val news = old.map { f ->
            val ctx = object : RowContext {
                override fun field(name: String): Any? = f.attrs[name]
                override fun special(name: String): Any? {
                    val g = f.geom
                    return when (name) {
                        "area" -> g?.let { Geo.area(it) }
                        "length", "perimeter" -> g?.let { Geo.length(it) }
                        "x" -> g?.centroid?.x
                        "y" -> g?.centroid?.y
                        "id" -> f.id.toDouble()
                        else -> null
                    }
                }
            }
            val v = try { fn(ctx) } catch (e: Exception) { bad++; null }
            Feature(f.id, f.geom, f.attrs + (field to convertValue(ftype, v)))
        }
        commit(t, old, news)
        say(if (bad == 0) "✅ حُسب الحقل «$field» لـ ${news.size} سجل (يمكن التراجع)" else "⚠️ تعذر الحساب في $bad سجل")
    }

    fun undo() = work {
        val s = undoStack.removeLastOrNull() ?: return@work
        redoStack.add(s)
        commit(s.table, s.added, s.removed, record = false)
        withContext(Dispatchers.Main) { selection = emptyList(); selVertex = null }
    }

    fun redo() = work {
        val s = redoStack.removeLastOrNull() ?: return@work
        undoStack.add(s)
        commit(s.table, s.removed, s.added, record = false)
        withContext(Dispatchers.Main) { selection = emptyList(); selVertex = null }
    }

    // ---------- إنشاء الطبقات والتصدير ----------
    fun createLayer(name: String, kind: GeomKind, fields: List<FieldDef>) = work {
        val g = gp ?: return@work
        val info = g.addLayer(ParsedLayer(name.ifBlank { "طبقة جديدة" }, kind, fields, emptyList(), Crs.WGS84, "طبقة جديدة"))
        val ls = g.layers()
        withContext(Dispatchers.Main) { layers = ls; if (kind != GeomKind.NONE) geojson = geojson + (info.table to GeoJsonIO.write(emptyList(), fields)); showCreateLayer = false; message = "✅ أُنشئت الطبقة — اضغط ✏️ تحرير لبدء الرسم" }
    }

    fun exportLayer(l: LayerInfo, format: String, crs: Crs.Def) = work("جاري التجهيز…") {
        val feats = gp!!.features(l.table)
        val conv = if (crs.epsg == 4326) feats else feats.map { f -> Feature(f.id, f.geom?.let { Crs.reproject(it, Crs.WGS84, crs) }, f.attrs) }
        val s = safe(l.name)
        val (fn, mime, bytes) = when (format) {
            "shp" -> Triple("$s.zip", "application/zip", ShapefileWriter.zip(s, ShapefileWriter.write(l.kind, l.fields, conv, crs)))
            "csv" -> Triple("$s.csv", "text/csv", TextExporters.csv(l.kind, l.fields, conv))
            "kml" -> Triple("$s.kml", "application/vnd.google-earth.kml+xml", TextExporters.kml(l.name, l.fields, feats))
            else -> Triple("$s.geojson", "application/geo+json", GeoJsonIO.write(feats, l.fields, withId = false).toByteArray())
        }
        gp?.log("تصدير", "${l.name} → $format ${if (format == "shp" || format == "csv") "EPSG:" + crs.epsg else ""}")
        withContext(Dispatchers.Main) { exportRequest = ExportRequest(fn, mime) { out -> out.write(bytes) } }
    }
}
