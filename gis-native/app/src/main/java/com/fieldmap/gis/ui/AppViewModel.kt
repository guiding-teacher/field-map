package com.fieldmap.gis.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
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
import com.fieldmap.gis.gis.Crs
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
data class TableData(val layer: LayerInfo, val rows: List<Feature>, val truncated: Boolean)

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
    var table by mutableStateOf<TableData?>(null)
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
        gp?.close()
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
        val out = Importer.parse(readUris(uris))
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
    fun deleteLayer(t: String) = mutate { it.deleteLayer(t) }
    fun duplicateLayer(t: String) = work("جاري النسخ…") {
        val g = gp ?: return@work
        val info = g.duplicateLayer(t)
        val json = if (info.kind != GeomKind.NONE) GeoJsonIO.write(g.features(info.table), info.fields) else null
        val ls = g.layers()
        withContext(Dispatchers.Main) { layers = ls; if (json != null) geojson = geojson + (info.table to json) }
    }

    fun zoomToLayer(l: LayerInfo) { zoomTo = l.bounds?.let { if (it[0] == it[2] && it[1] == it[3]) listOf(it[0] - 0.002, it[1] - 0.002, it[2] + 0.002, it[3] + 0.002) else it } }

    fun showTable(l: LayerInfo) = work("جاري تحميل الجدول…") {
        val rows = gp!!.features(l.table)
        withContext(Dispatchers.Main) { table = TableData(l, rows.take(1000), rows.size > 1000) }
    }

    fun showLogs() = work { val l = gp?.logs() ?: return@work; withContext(Dispatchers.Main) { logs = l } }

    fun exportLayerGeoJson(l: LayerInfo) = work {
        val feats = gp!!.features(l.table)
        withContext(Dispatchers.Main) {
            exportRequest = ExportRequest("${safe(l.name)}.geojson", "application/geo+json") { out -> out.write(GeoJsonIO.write(feats, l.fields, withId = false).toByteArray()) }
        }
    }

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
}
