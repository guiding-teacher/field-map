package com.fieldmap.gis.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fieldmap.gis.domain.Feature
import com.fieldmap.gis.domain.FieldDef
import com.fieldmap.gis.domain.FieldType
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.domain.LayerInfo
import com.fieldmap.gis.gis.Crs
import com.fieldmap.gis.gis.CsvIO
import com.fieldmap.gis.gis.Geo
import com.fieldmap.gis.gis.Stats
import org.locationtech.jts.geom.Coordinate
import java.util.Locale

fun typeAr(t: FieldType) = when (t) { FieldType.TEXT -> "نص"; FieldType.INTEGER -> "عدد صحيح"; FieldType.REAL -> "عشري"; FieldType.DATE -> "تاريخ"; FieldType.BOOL -> "منطقي" }

@Composable
fun TypeDropdown(value: FieldType, onChange: (FieldType) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(typeAr(value)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            FieldType.entries.forEach { t -> DropdownMenuItem(text = { Text(typeAr(t)) }, onClick = { open = false; onChange(t) }) }
        }
    }
}

/** يحلل "خط العرض, خط الطول" بأرقام لاتينية أو عربية */
fun parseLatLng(s: String): Coordinate? {
    val parts = CsvIO.normalizeNumber(s.trim().replace('،', ';')).split(Regex("[,;\\s]+")).filter { it.isNotEmpty() }
    if (parts.size != 2) return null
    val lat = parts[0].toDoubleOrNull() ?: return null
    val lng = parts[1].toDoubleOrNull() ?: return null
    return if (lat in -90.0..90.0 && lng in -180.0..180.0) Coordinate(lng, lat) else null
}

@Composable
fun EditDialogs(vm: AppViewModel) {
    vm.attrFeature?.let { AttrDialog(vm, it) }
    if (vm.showCreateLayer) CreateLayerDialog(vm)
    vm.exportDialogLayer?.let { ExportDialog(vm, it) }
}

@Composable
fun AttrDialog(vm: AppViewModel, f: Feature) {
    val ctx = LocalContext.current
    val t = vm.editTable ?: vm.tableLayer?.table
    val layer = vm.layers.firstOrNull { it.table == t } ?: run { vm.attrFeature = null; return }
    val texts = remember(f.id) { mutableStateListOf<String>().also { l -> layer.fields.forEach { l.add(f.attrs[it.name]?.let { v -> if (v is Double && v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString() } ?: "") } } }
    AlertDialog(
        onDismissRequest = { vm.attrFeature = null },
        title = { Text("خصائص المعلم #${f.id}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (f.geom != null) Text(when (layer.kind) { GeomKind.POLYGON -> "المساحة: " + Units2.area(Geo.area(f.geom)); GeomKind.LINE -> "الطول: " + Units2.len(Geo.length(f.geom)); else -> "" }, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                layer.fields.forEachIndexed { i, fd ->
                    if (fd.type == FieldType.BOOL) Row(verticalAlignment = Alignment.CenterVertically) { Text(fd.name, Modifier.weight(1f)); Switch(checked = texts[i] == "true", onCheckedChange = { texts[i] = it.toString() }) }
                    else OutlinedTextField(value = texts[i], onValueChange = { texts[i] = it }, label = { Text("${fd.name} (${typeAr(fd.type)})") }, singleLine = fd.type != FieldType.TEXT,
                        keyboardOptions = KeyboardOptions(keyboardType = if (fd.type == FieldType.INTEGER || fd.type == FieldType.REAL) KeyboardType.Decimal else KeyboardType.Text), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp))
                }
                if (layer.fields.isEmpty()) Text("لا توجد حقول. أضف حقولاً من الجدول.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val m = LinkedHashMap<String, Any?>()
                for ((i, fd) in layer.fields.withIndex()) {
                    val v = convertValue(fd.type, texts[i])
                    if (texts[i].isNotBlank() && v == null) { Toast.makeText(ctx, "القيمة في «${fd.name}» لا تناسب نوعه", Toast.LENGTH_LONG).show(); return@TextButton }
                    m[fd.name] = v
                }
                vm.saveAttrs(f, m); vm.attrFeature = null
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = { vm.attrFeature = null }) { Text("إغلاق") } },
    )
}

object Units2 {
    fun area(m2: Double) = String.format(Locale.US, "%,.2f م² (%,.3f دونم)", m2, m2 / com.fieldmap.gis.gis.Units.dunumM2)
    fun len(m: Double) = String.format(Locale.US, "%,.2f م", m)
}

@Composable
fun CreateLayerDialog(vm: AppViewModel) {
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(GeomKind.POLYGON) }
    val fields = remember { mutableStateListOf(FieldDef("الاسم", FieldType.TEXT)) }
    var nf by remember { mutableStateOf("") }
    var nt by remember { mutableStateOf(FieldType.TEXT) }
    AlertDialog(
        onDismissRequest = { vm.showCreateLayer = false }, title = { Text("طبقة جديدة") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("اسم الطبقة") }, singleLine = true)
                Text("نوع الهندسة:", Modifier.padding(top = 8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GeomKind.entries.forEach { k -> if (k == kind) Button(onClick = {}) { Text(k.ar) } else OutlinedButton(onClick = { kind = k }) { Text(k.ar) } }
                }
                Text("الحقول (الإحداثيات تُحفظ WGS84):", Modifier.padding(top = 8.dp))
                fields.forEachIndexed { i, f -> Row(verticalAlignment = Alignment.CenterVertically) { Text("${f.name} — ${typeAr(f.type)}", Modifier.weight(1f)); TextButton(onClick = { fields.removeAt(i) }) { Text("✖") } } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = nf, onValueChange = { nf = it }, label = { Text("حقل جديد") }, singleLine = true, modifier = Modifier.weight(1f))
                    TypeDropdown(nt) { nt = it }
                    TextButton(onClick = { if (nf.isNotBlank() && fields.none { it.name == nf.trim() }) { fields.add(FieldDef(nf.trim(), nt)); nf = "" } }) { Text("＋") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.createLayer(name, kind, fields.toList()) }) { Text("إنشاء") } },
        dismissButton = { TextButton(onClick = { vm.showCreateLayer = false }) { Text("إلغاء") } },
    )
}

@Composable
fun ExportDialog(vm: AppViewModel, l: LayerInfo) {
    var fmt by remember { mutableStateOf(if (l.kind == GeomKind.NONE) "csv" else "shp") }
    var crs by remember { mutableStateOf(Crs.WGS84) }
    val formats = if (l.kind == GeomKind.NONE) listOf("csv" to "CSV") else listOf("shp" to "Shapefile (ZIP)", "geojson" to "GeoJSON", "kml" to "KML", "csv" to "CSV")
    AlertDialog(
        onDismissRequest = { vm.exportDialogLayer = null }, title = { Text("تصدير «${l.name}»") },
        text = {
            Column {
                formats.forEach { (k, n) -> Row(Modifier.fillMaxWidth().clickable { fmt = k }, verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = fmt == k, onCheckedChange = { fmt = k }); Text(n) } }
                if (fmt == "shp" || fmt == "csv") { Text("نظام الإحداثيات للتصدير:", Modifier.padding(top = 8.dp)); CrsPicker(crs) { crs = it } }
                else Text("GeoJSON وKML دائماً بنظام WGS84.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                if (fmt == "shp") Text("يشمل .shp .shx .dbf .prj .cpg بترميز UTF-8 للعربية.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        },
        confirmButton = { TextButton(onClick = { vm.exportLayer(l, fmt, crs); vm.exportDialogLayer = null }) { Text("تصدير") } },
        dismissButton = { TextButton(onClick = { vm.exportDialogLayer = null }) { Text("إلغاء") } },
    )
}

/** لوحة التحرير فوق الخريطة */
@Composable
fun EditPanel(
    vm: AppViewModel, layer: LayerInfo, center: Coordinate?, mode: String, onMode: (String) -> Unit,
    draft: List<Coordinate>, onDraft: (List<Coordinate>) -> Unit, drawOp: String?, onDrawOp: (String?) -> Unit, modifier: Modifier,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmVertex by remember { mutableStateOf(false) }
    var coordDlg by remember { mutableStateOf(false) }
    var bufferDlg by remember { mutableStateOf(false) }
    var opsMenu by remember { mutableStateOf(false) }
    val sel = remember(vm.selection, vm.editVersion) { vm.selectedFeatures() }
    val one = sel.singleOrNull()
    val drawKind = when (drawOp) { "split" -> GeomKind.LINE; "erase" -> GeomKind.POLYGON; else -> layer.kind }
    val need = when (drawKind) { GeomKind.POINT -> 1; GeomKind.LINE -> 2; else -> 3 }
    fun here(): Coordinate? = center?.let { c -> if (vm.snapOn) vm.snapPoint(c) ?: c else c }

    fun addVertex(c: Coordinate) {
        if (drawKind == GeomKind.POINT && drawOp == null) vm.addFeature(layer.table, org.locationtech.jts.geom.GeometryFactory().createPoint(c), openAttrs = false)
        else onDraft(draft + c)
    }
    fun finish() {
        val gf = org.locationtech.jts.geom.GeometryFactory()
        if (drawOp != null) { vm.applyShape(drawOp, draft); onDrawOp(null); onDraft(emptyList()); onMode("select"); return }
        val g = if (drawKind == GeomKind.LINE) gf.createLineString(draft.toTypedArray()) else gf.createPolygon((draft + draft.first()).toTypedArray())
        vm.addFeature(layer.table, g); onDraft(emptyList())
    }

    Card(modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Column(Modifier.padding(8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("✏️ ${layer.name}", fontWeight = FontWeight.Bold)
                TextButton(onClick = { vm.undo() }, enabled = vm.undoCount > 0) { Text("↩ تراجع") }
                TextButton(onClick = { vm.redo() }, enabled = vm.redoCount > 0) { Text("↪ إعادة") }
                TextButton(onClick = { vm.stopEditing() }) { Text("✖ إنهاء التحرير", color = Color.Red) }
            }
            if (layer.kind == GeomKind.NONE) { Text("هذه طبقة جدول بلا هندسة: عدّلها من 📋 الجدول.", style = MaterialTheme.typography.bodySmall); return@Column }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (mode == "select") Button(onClick = {}) { Text("👆 تحديد") } else OutlinedButton(onClick = { onMode("select"); onDraft(emptyList()); onDrawOp(null) }) { Text("👆 تحديد") }
                if (mode == "draw") Button(onClick = {}) { Text("✏️ رسم") } else OutlinedButton(onClick = { onMode("draw") }) { Text("✏️ رسم") }
                if (vm.multiSelect) Button(onClick = { vm.multiSelect = false }) { Text("☑ متعدد") } else OutlinedButton(onClick = { vm.multiSelect = true }) { Text("☐ متعدد") }
                if (vm.snapOn) Button(onClick = { vm.snapOn = false }) { Text("🧲 التقاط ${vm.snapTol.toInt()}م") } else OutlinedButton(onClick = { vm.snapOn = true; vm.warmSnapCaches() }) { Text("🧲 التقاط") }
                OutlinedButton(onClick = { coordDlg = true }) { Text("⌖ إحداثيات") }
            }
            if (mode == "draw") {
                Text(
                    when { drawOp == "split" -> "ارسم خط القص عبر المعلم المحدد"; drawOp == "erase" -> "ارسم مضلع المحو فوق المعلم المحدد"; else -> "حرّك الخريطة ليقع المركز (＋) على الموضع ثم اضغط «رأس هنا» — أو المس الخريطة مباشرة" } + "  •  الرؤوس: ${draft.size}",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = { here()?.let { addVertex(it) } }) { Text(if (drawKind == GeomKind.POINT && drawOp == null) "＋ نقطة هنا" else "＋ رأس هنا") }
                    OutlinedButton(onClick = { onDraft(draft.dropLast(1)) }, enabled = draft.isNotEmpty()) { Text("↩ رأس") }
                    FilledTonalButton(onClick = { finish() }, enabled = draft.size >= need && !(drawKind == GeomKind.POINT && drawOp == null)) { Text("✔ إنهاء") }
                    OutlinedButton(onClick = { onDraft(emptyList()); onDrawOp(null) }) { Text("✖ إلغاء") }
                }
            } else {
                Text(if (sel.isEmpty()) "اضغط معلماً لتحديده. (☑ متعدد لتحديد أكثر من معلم)" else "المحدد: ${sel.size}" + (one?.geom?.let { g -> " • " + (if (layer.kind == GeomKind.POLYGON) Units2.area(Geo.area(g)) else if (layer.kind == GeomKind.LINE) Units2.len(Geo.length(g)) else "") } ?: "") + (if (vm.selVertex != null) " • رأس مختار" else ""), style = MaterialTheme.typography.bodySmall)
                if (sel.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (one != null) OutlinedButton(onClick = { vm.attrFeature = one }) { Text("📋 خصائص") }
                    OutlinedButton(onClick = { center?.let { vm.moveSelectedTo(here() ?: it) } }) { Text("↔ نقل للمركز") }
                    if (one != null && layer.kind != GeomKind.POINT) {
                        OutlinedButton(onClick = { here()?.let { vm.insertVertexAt(it) } }) { Text("＋ رأس هنا") }
                        if (vm.selVertex != null) {
                            OutlinedButton(onClick = { here()?.let { vm.moveVertexTo(it) } }) { Text("📍 الرأس هنا") }
                            OutlinedButton(onClick = { confirmVertex = true }) { Text("🗑 الرأس", color = Color.Red) }
                        }
                    }
                    OutlinedButton(onClick = { vm.copySelected() }) { Text("⧉ نسخ") }
                    Box {
                        FilledTonalButton(onClick = { opsMenu = true }) { Text("🧰 عمليات") }
                        DropdownMenu(expanded = opsMenu, onDismissRequest = { opsMenu = false }) {
                            val ops = buildList {
                                if (layer.kind != GeomKind.POINT) add("merge" to "🔗 دمج المحدد")
                                if (layer.kind == GeomKind.POLYGON) { add("subtract" to "➖ طرح (الأول − الباقي)"); add("intersect" to "✳️ تقاطع") }
                                if (layer.kind != GeomKind.POINT) add("split" to "🔪 تقسيم بخط مرسوم")
                                if (layer.kind == GeomKind.POLYGON) add("erase" to "🕳️ محو بمضلع مرسوم")
                                add("explode" to "💥 فصل الأجزاء"); add("buffer" to "⭕ حرم (Buffer) بالمتر"); add("fix" to "🩹 فحص وإصلاح الهندسة")
                            }
                            ops.forEach { (k, n) -> DropdownMenuItem(text = { Text(n) }, onClick = {
                                opsMenu = false
                                when (k) { "split", "erase" -> { onDrawOp(k); onDraft(emptyList()); onMode("draw") }; "buffer" -> bufferDlg = true; else -> vm.runOp(k) }
                            }) }
                        }
                    }
                    OutlinedButton(onClick = { confirmDelete = true }) { Text("🗑 حذف", color = Color.Red) }
                }
            }
        }
    }
    if (confirmDelete) ConfirmDialog("حذف ${sel.size} معلم؟ (يمكنك التراجع)", { confirmDelete = false }) { confirmDelete = false; vm.deleteSelected() }
    if (confirmVertex) ConfirmDialog("حذف الرأس المختار؟ (إن لم يبق للشكل رؤوس كافية سيُحذف الشكل)", { confirmVertex = false }) { confirmVertex = false; vm.deleteVertex() }
    if (bufferDlg) NameDialog("حرم (Buffer)", "المسافة بالأمتار", "50", { bufferDlg = false }) { s -> bufferDlg = false; vm.runOp("buffer", CsvIO.toDouble(s, true) ?: 0.0) }
    if (coordDlg) NameDialog("إدخال إحداثي", "خط العرض, خط الطول (WGS84)", center?.let { String.format(Locale.US, "%.6f, %.6f", it.y, it.x) } ?: "", { coordDlg = false }) { s ->
        coordDlg = false
        val c = parseLatLng(s)
        if (c == null) vm.message = "إحداثيات غير صالحة"
        else if (mode == "draw") addVertex(c)
        else if (vm.selVertex != null) vm.moveVertexTo(c)
        else vm.message = "فعّل وضع الرسم لإضافة رأس، أو اختر رأساً لنقله"
    }
}

/** جدول الخصائص القابل للتحرير */
@Composable
fun TableScreen(vm: AppViewModel, layer0: LayerInfo) {
    val layer = vm.layers.firstOrNull { it.table == layer0.table } ?: run { vm.tableLayer = null; return }
    var q by remember { mutableStateOf("") }
    var sortF by remember { mutableStateOf<String?>(null) }
    var asc by remember { mutableStateOf(true) }
    var sel by remember { mutableStateOf(setOf<Long>()) }
    var cell by remember { mutableStateOf<Triple<Long, FieldDef, String>?>(null) }
    var hdr by remember { mutableStateOf<String?>(null) }
    var dlg by remember { mutableStateOf<String?>(null) }
    val all = remember(vm.editVersion, layer.table) { vm.featuresOf(layer.table) }
    val rows = remember(all, q, sortF, asc) {
        val ql = q.trim().lowercase()
        var r = if (ql.isEmpty()) all else all.filter { f -> f.attrs.values.any { v -> v?.toString()?.lowercase()?.contains(ql) == true } }
        sortF?.let { k ->
            val cmp = Comparator<Feature> { a, b ->
                val x = a.attrs[k]; val y = b.attrs[k]
                when { x == null && y == null -> 0; x == null -> 1; y == null -> -1; x is Number && y is Number -> x.toDouble().compareTo(y.toDouble()); else -> x.toString().compareTo(y.toString()) }
            }
            r = r.sortedWith(if (asc) cmp else cmp.reversed())
        }
        r
    }
    val spatial = layer.kind != GeomKind.NONE
    val extra = when (layer.kind) { GeomKind.POLYGON -> "المساحة م²"; GeomKind.LINE -> "الطول م"; else -> null }
    val w = 130.dp

    Dialog(onDismissRequest = { vm.tableLayer = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("📋 ${layer.name} — ${rows.size}/${layer.count} سجل" + if (sel.isNotEmpty()) " • محدد ${sel.size}" else "", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    TextButton(onClick = { vm.tableLayer = null }) { Text("إغلاق") }
                }
                OutlinedTextField(value = q, onValueChange = { q = it }, label = { Text("🔍 بحث في كل الحقول") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { dlg = "addField" }) { Text("＋ حقل") }
                    OutlinedButton(onClick = { vm.addRecord(layer.table) }) { Text("＋ سجل") }
                    OutlinedButton(onClick = { dlg = "calc" }) { Text("🧮 حاسبة الحقول") }
                    OutlinedButton(onClick = { sel = if (sel.size == rows.size) emptySet() else rows.map { it.id }.toSet() }) { Text("☑ الكل/لا شيء") }
                    OutlinedButton(onClick = { dlg = "delRows" }, enabled = sel.isNotEmpty()) { Text("🗑 حذف المحدد", color = if (sel.isNotEmpty()) Color.Red else Color.Gray) }
                    if (spatial) OutlinedButton(onClick = { vm.selectOnMap(layer.table, (if (sel.isEmpty()) rows.map { it.id } else sel.toList())) }) { Text("📍 عرض على الخريطة") }
                    OutlinedButton(onClick = { vm.exportDialogLayer = layer }) { Text("⤓ تصدير") }
                }
                Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    Column {
                        Row(Modifier.background(MaterialTheme.colorScheme.primaryContainer)) {
                            Text("", Modifier.width(48.dp).padding(6.dp))
                            Text("#", Modifier.width(56.dp).padding(6.dp), fontWeight = FontWeight.Bold)
                            if (extra != null) Text(extra, Modifier.width(w).padding(6.dp), fontWeight = FontWeight.Bold)
                            layer.fields.forEach { fd ->
                                Box(Modifier.width(w)) {
                                    Text(fd.name + (if (sortF == fd.name) (if (asc) " ▲" else " ▼") else "") + "\n" + typeAr(fd.type), Modifier.clickable { hdr = fd.name }.padding(6.dp).fillMaxWidth(), fontWeight = FontWeight.Bold, maxLines = 2, style = MaterialTheme.typography.bodySmall)
                                    DropdownMenu(expanded = hdr == fd.name, onDismissRequest = { hdr = null }) {
                                        DropdownMenuItem(text = { Text("فرز تصاعدي") }, onClick = { sortF = fd.name; asc = true; hdr = null })
                                        DropdownMenuItem(text = { Text("فرز تنازلي") }, onClick = { sortF = fd.name; asc = false; hdr = null })
                                        DropdownMenuItem(text = { Text("إلغاء الفرز") }, onClick = { sortF = null; hdr = null })
                                        DropdownMenuItem(text = { Text("📊 إحصاءات الحقل") }, onClick = { dlg = "stats:${fd.name}"; hdr = null })
                                        DropdownMenuItem(text = { Text("✏️ إعادة تسمية") }, onClick = { dlg = "rename:${fd.name}"; hdr = null })
                                        DropdownMenuItem(text = { Text("🔁 تغيير النوع") }, onClick = { dlg = "type:${fd.name}"; hdr = null })
                                        DropdownMenuItem(text = { Text("🗑 حذف الحقل") }, onClick = { dlg = "delField:${fd.name}"; hdr = null })
                                    }
                                }
                            }
                        }
                        LazyColumn {
                            items(rows, key = { it.id }) { f ->
                                Row(Modifier.background(if (f.id in sel) Color(0x2214B8A6) else Color.Transparent), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = f.id in sel, onCheckedChange = { c -> sel = if (c) sel + f.id else sel - f.id }, modifier = Modifier.width(48.dp))
                                    Text("${f.id}", Modifier.width(56.dp).padding(6.dp), style = MaterialTheme.typography.bodySmall)
                                    if (extra != null) {
                                        val v = f.geom?.let { g -> if (layer.kind == GeomKind.POLYGON) Geo.area(g) else Geo.length(g) }
                                        Text(v?.let { String.format(Locale.US, "%,.2f", it) } ?: "", Modifier.width(w).padding(6.dp), style = MaterialTheme.typography.bodySmall)
                                    }
                                    layer.fields.forEach { fd ->
                                        val t = f.attrs[fd.name]?.let { v -> if (v is Double && v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString() } ?: ""
                                        Text(t, Modifier.width(w).clickable { cell = Triple(f.id, fd, t) }.padding(6.dp), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
                Text("اضغط على أي خانة لتعديلها • اضغط عنوان الحقل للفرز والإحصاء وتغيير النوع • كل تعديل قابل للتراجع من لوحة التحرير", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
            }
        }
    }

    cell?.let { (fid, fd, cur) ->
        var t by remember(fid, fd.name) { mutableStateOf(cur) }
        AlertDialog(
            onDismissRequest = { cell = null }, title = { Text("${fd.name} — #$fid") },
            text = {
                if (fd.type == FieldType.BOOL) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("true" to "نعم", "false" to "لا", "" to "فارغ").forEach { (k, n) -> if (t == k) Button(onClick = {}) { Text(n) } else OutlinedButton(onClick = { t = k }) { Text(n) } } }
                else OutlinedTextField(value = t, onValueChange = { t = it }, label = { Text(typeAr(fd.type)) }, keyboardOptions = KeyboardOptions(keyboardType = if (fd.type == FieldType.INTEGER || fd.type == FieldType.REAL) KeyboardType.Decimal else KeyboardType.Text))
            },
            confirmButton = { TextButton(onClick = { vm.setCell(layer.table, fid, fd.name, t); cell = null }) { Text("حفظ") } },
            dismissButton = { TextButton(onClick = { cell = null }) { Text("إلغاء") } },
        )
    }

    val d = dlg
    val dn = d?.substringAfter(':', "")
    when {
        d == "addField" -> AddFieldDialog({ dlg = null }) { n, t -> vm.addField(layer.table, n, t); dlg = null }
        d == "calc" -> CalcDialog(layer, { dlg = null }) { f, t, e -> vm.calcField(layer.table, f, t, e); dlg = null }
        d == "delRows" -> ConfirmDialog("حذف ${sel.size} سجل؟ (يمكن التراجع)", { dlg = null }) { vm.deleteRecords(layer.table, sel); sel = emptySet(); dlg = null }
        d?.startsWith("stats:") == true -> {
            val s = Stats.of(all.map { it.attrs[dn] })
            AlertDialog(onDismissRequest = { dlg = null }, title = { Text("إحصاءات «$dn»") }, text = {
                Text("العدد: ${s.count}\nالفارغ: ${s.nulls}\nالقيم المختلفة: ${s.unique}" + if (s.numeric) String.format(Locale.US, "\nالمجموع: %,.4f\nالمتوسط: %,.4f\nالأدنى: %,.4f\nالأعلى: %,.4f", s.sum, s.mean, s.min, s.max) else "")
            }, confirmButton = { TextButton(onClick = { dlg = null }) { Text("إغلاق") } })
        }
        d?.startsWith("rename:") == true -> NameDialog("إعادة تسمية الحقل", "الاسم الجديد", dn!!, { dlg = null }) { vm.renameField(layer.table, dn, it); dlg = null }
        d?.startsWith("delField:") == true -> ConfirmDialog("حذف الحقل «$dn» وكل قيمه؟ (لا يمكن التراجع)", { dlg = null }) { vm.deleteField(layer.table, dn!!); dlg = null }
        d?.startsWith("type:") == true -> AlertDialog(onDismissRequest = { dlg = null }, title = { Text("نوع جديد للحقل «$dn»") }, text = {
            Column { Text("القيم التي لا تناسب النوع الجديد تصبح فارغة.", style = MaterialTheme.typography.bodySmall); FieldType.entries.forEach { t -> TextButton(onClick = { vm.changeFieldType(layer.table, dn!!, t); dlg = null }) { Text(typeAr(t)) } } }
        }, confirmButton = { TextButton(onClick = { dlg = null }) { Text("إلغاء") } })
    }
}

@Composable
fun AddFieldDialog(onDismiss: () -> Unit, onOk: (String, FieldType) -> Unit) {
    var n by remember { mutableStateOf("") }
    var t by remember { mutableStateOf(FieldType.TEXT) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("حقل جديد") }, text = {
        Column { OutlinedTextField(value = n, onValueChange = { n = it }, label = { Text("اسم الحقل") }, singleLine = true); TypeDropdown(t) { t = it } }
    }, confirmButton = { TextButton(onClick = { if (n.isNotBlank()) onOk(n.trim(), t) }) { Text("إضافة") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } })
}

@Composable
fun CalcDialog(layer: LayerInfo, onDismiss: () -> Unit, onOk: (String, FieldType, String) -> Unit) {
    var f by remember { mutableStateOf("") }
    var t by remember { mutableStateOf(FieldType.REAL) }
    var e by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("🧮 حاسبة الحقول") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(value = f, onValueChange = { f = it }, label = { Text("الحقل الهدف (موجود أو جديد)") }, singleLine = true)
            Text("نوعه إن كان جديداً:", style = MaterialTheme.typography.bodySmall); TypeDropdown(t) { t = it }
            OutlinedTextField(value = e, onValueChange = { e = it }, label = { Text("التعبير") }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("\$area" to "المساحة م²", "\$area / 2500" to "دونم", "\$length" to "الطول/المحيط", "\$x" to "خط الطول", "\$y" to "خط العرض", "\$id" to "المعرف").forEach { (x, n) -> OutlinedButton(onClick = { e += x }) { Text(n) } }
            }
            Text("حقول: [اسم الحقل] • عمليات: + - * / % || • دوال: round upper lower if coalesce concat substr len abs sqrt min max • مثال: round(\$area / 2500, 3)\nالحقول المتاحة: " + layer.fields.joinToString("، ") { it.name }, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        }
    }, confirmButton = { TextButton(onClick = { if (f.isNotBlank() && e.isNotBlank()) onOk(f.trim(), t, e) }) { Text("احسب") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } })
}
