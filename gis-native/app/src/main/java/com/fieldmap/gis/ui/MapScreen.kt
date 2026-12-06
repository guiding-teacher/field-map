package com.fieldmap.gis.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.fieldmap.gis.data.GeoPackage
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.domain.LayerInfo
import com.fieldmap.gis.gis.Crs
import com.fieldmap.gis.gis.Geo
import com.fieldmap.gis.gis.GeomEdit
import com.fieldmap.gis.gis.Units
import org.json.JSONObject
import org.locationtech.jts.geom.Coordinate
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val mapView = remember { MapLibre.getInstance(ctx); MapView(ctx).also { it.onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var center by remember { mutableStateOf<LatLng?>(null) }
    var zoom by remember { mutableStateOf(0.0) }
    var showLayers by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var measuring by remember { mutableStateOf(false) }
    var areaMode by remember { mutableStateOf(false) }
    var pts by remember { mutableStateOf(listOf<LatLng>()) }
    var identified by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    val measuringNow by rememberUpdatedState(measuring)
    val layersNow by rememberUpdatedState(vm.layers)
    var editMode by remember { mutableStateOf("select") }
    var draft by remember { mutableStateOf(listOf<Coordinate>()) }
    var drawOp by remember { mutableStateOf<String?>(null) }
    val editModeNow by rememberUpdatedState(editMode)
    val drawOpNow by rememberUpdatedState(drawOp)
    val draftNow by rememberUpdatedState(draft)
    val editingLayer = vm.layers.firstOrNull { it.table == vm.editTable }
    val editingNow by rememberUpdatedState(editingLayer)

    BackHandler { if (vm.editTable != null) vm.stopEditing() else if (measuring) { measuring = false; pts = emptyList() } else vm.closeProject() }

    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            val st = owner.lifecycle.currentState
            if (st.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (st.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            map = m
            val cam = vm.savedCamera()
            m.cameraPosition = CameraPosition.Builder().target(if (cam != null) LatLng(cam[0], cam[1]) else LatLng(33.3, 44.4)).zoom(cam?.get(2) ?: 5.0).build()
            m.addOnCameraMoveListener { m.cameraPosition.target?.let { center = it }; zoom = m.cameraPosition.zoom }
            m.addOnCameraIdleListener { m.cameraPosition.target?.let { vm.saveCamera(it.latitude, it.longitude, m.cameraPosition.zoom) } }
            m.addOnMapClickListener { ll ->
                val el = editingNow
                if (measuringNow) pts = pts + ll
                else if (el != null && el.kind != GeomKind.NONE) {
                    if (editModeNow == "draw") {
                        var c = Coordinate(ll.longitude, ll.latitude)
                        if (vm.snapOn) vm.snapPoint(c)?.let { c = it }
                        val kind = when (drawOpNow) { "split" -> GeomKind.LINE; "erase" -> GeomKind.POLYGON; else -> el.kind }
                        if (kind == GeomKind.POINT && drawOpNow == null) vm.addFeature(el.table, org.locationtech.jts.geom.GeometryFactory().createPoint(c), openAttrs = false)
                        else draft = draftNow + c
                    } else {
                        // 1) التقاط رأس من المعلم المفرد المحدد
                        val one = vm.selectedFeatures().singleOrNull()
                        val sp = m.projection.toScreenLocation(ll)
                        var hit: GeomEdit.VRef? = null
                        if (one?.geom != null && el.kind != GeomKind.POINT) {
                            var best = 40f * ctx.resources.displayMetrics.density / 2.5f
                            for ((ref, c) in GeomEdit.vertices(one.geom)) {
                                val q = m.projection.toScreenLocation(LatLng(c.y, c.x))
                                val d = Math.hypot((q.x - sp.x).toDouble(), (q.y - sp.y).toDouble()).toFloat()
                                if (d < best) { best = d; hit = ref }
                            }
                        }
                        if (hit != null) vm.selVertex = hit
                        else {
                            val ids = MapStyle.layerIds(el).filter { m.style?.getLayer(it) != null }.toTypedArray()
                            val f = if (ids.isEmpty()) emptyList() else m.queryRenderedFeatures(sp, *ids)
                            val fid = f.firstOrNull()?.properties()?.get("_fid")?.asLong
                            if (fid == null) { if (!vm.multiSelect) vm.select(emptyList()) }
                            else if (vm.multiSelect) vm.select(if (fid in vm.selection) vm.selection - fid else vm.selection + fid)
                            else vm.select(listOf(fid))
                        }
                    }
                }
                else {
                    val ids = layersNow.filter { it.visible }.flatMap { MapStyle.layerIds(it) }.filter { m.style?.getLayer(it) != null }.toTypedArray()
                    if (ids.isNotEmpty()) {
                        val f = m.queryRenderedFeatures(m.projection.toScreenLocation(ll), *ids)
                        val props = f.firstOrNull()?.properties()?.toString()
                        if (props != null) {
                            val o = JSONObject(props)
                            identified = o.keys().asSequence().filter { it != "_fid" }.map { it to o.opt(it).toString() }.toList().ifEmpty { listOf("—" to "لا خصائص") }
                        }
                    }
                }
                true
            }
        }
    }

    val styleJson = remember(vm.layers, vm.geojson, vm.basemap) { MapStyle.build(vm.layers, vm.geojson, vm.basemap) }
    LaunchedEffect(map, styleJson) {
        val m = map ?: return@LaunchedEffect
        style = null
        m.setStyle(Style.Builder().fromJson(styleJson)) { s -> style = s }
    }
    LaunchedEffect(style, pts, areaMode, draft, editingLayer?.kind, drawOp) {
        val src = style?.getSourceAs<GeoJsonSource>("measure") ?: return@LaunchedEffect
        if (vm.editTable != null && draft.isNotEmpty()) {
            val poly = (drawOp == null && editingLayer?.kind == GeomKind.POLYGON) || drawOp == "erase"
            src.setGeoJson(MapStyle.measureJson(draft.map { doubleArrayOf(it.x, it.y) }, poly))
        } else src.setGeoJson(MapStyle.measureJson(pts.map { doubleArrayOf(it.longitude, it.latitude) }, areaMode))
    }
    LaunchedEffect(vm.editTable) { editMode = "select"; draft = emptyList(); drawOp = null; if (vm.editTable == null) vm.multiSelect = false }
    LaunchedEffect(style, vm.selection, vm.selVertex, vm.editVersion, vm.editTable) {
        val st = style ?: return@LaunchedEffect
        val sel = if (vm.editTable != null) vm.selectedFeatures() else emptyList()
        val geoms = sel.mapNotNull { it.geom }
        val one = sel.singleOrNull()?.geom
        val verts = if (one != null && editingLayer?.kind != GeomKind.POINT) GeomEdit.vertices(one).take(3000).map { (r, c) -> c to (r == vm.selVertex) } else emptyList()
        st.getSourceAs<GeoJsonSource>("sel")?.setGeoJson(MapStyle.selectionJson(geoms, verts))
    }
    LaunchedEffect(map, vm.zoomTo) {
        val m = map ?: return@LaunchedEffect
        val b = vm.zoomTo ?: return@LaunchedEffect
        var (w, s, e, n) = b
        if (e - w < 1e-6) { w -= 0.002; e += 0.002 }
        if (n - s < 1e-6) { s -= 0.002; n += 0.002 }
        m.easeCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(n, e, s, w), 90), 700)
        vm.zoomTo = null
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.inspectImport(uris) }

    val coords = pts.map { Coordinate(it.longitude, it.latitude) }
    val length = if (coords.size >= 2) Geo.pathLength((if (areaMode && coords.size >= 3) coords + coords.first() else coords).toTypedArray()) else 0.0
    val area = if (areaMode && coords.size >= 3) Geo.ringArea((coords + coords.first()).toTypedArray()) else 0.0

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        // شريط علوي: العودة واسم المشروع
        Row(Modifier.padding(8.dp).background(Color(0xE60B3B46), MaterialTheme.shapes.medium).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.closeProject() }) { Text("☰ المشاريع", color = Color.White) }
            Text(vm.current?.name ?: "", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 10.dp), maxLines = 1)
        }

        // أزرار جانبية
        Column(Modifier.align(Alignment.TopStart).padding(8.dp).padding(top = 52.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MapBtn("🗂️ الطبقات") { showLayers = true }
            MapBtn("📥 استيراد") { picker.launch(arrayOf("*/*")) }
            MapBtn(if (measuring) "✖ إنهاء القياس" else "📏 قياس") { measuring = !measuring; if (!measuring) pts = emptyList() }
            MapBtn("🎯 كل الطبقات") { vm.zoomTo = vm.layers.mapNotNull { it.bounds }.let { b -> if (b.isEmpty()) null else listOf(b.minOf { it[0] }, b.minOf { it[1] }, b.maxOf { it[2] }, b.maxOf { it[3] }) } }
            Box {
                MapBtn("🗺️ خريطة الأساس") { showMore = true }
                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                    listOf("osm" to "OpenStreetMap", "topo" to "طبوغرافية (OpenTopoMap)", "none" to "بدون خلفية (دون إنترنت)").forEach { (k, v) ->
                        DropdownMenuItem(text = { Text((if (vm.basemap == k) "✔ " else "") + v) }, onClick = { showMore = false; vm.chooseBasemap(k) })
                    }
                }
            }
            MapBtn("🧾 السجل") { vm.showLogs() }
        }

        // قياس
        if (measuring) {
            Card(Modifier.align(Alignment.BottomCenter).padding(bottom = 62.dp, start = 8.dp, end = 8.dp).fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (areaMode) Button(onClick = { areaMode = true }) { Text("مساحة") } else OutlinedButton(onClick = { areaMode = true }) { Text("مساحة") }
                        if (!areaMode) Button(onClick = { areaMode = false }) { Text("مسافة") } else OutlinedButton(onClick = { areaMode = false }) { Text("مسافة") }
                        OutlinedButton(onClick = { pts = pts.dropLast(1) }) { Text("↩") }
                        OutlinedButton(onClick = { pts = emptyList() }) { Text("مسح") }
                    }
                    Text(if (pts.isEmpty()) "اضغط على الخريطة لإضافة رؤوس القياس" else buildString {
                        append("الرؤوس: ${pts.size}")
                        if (length > 0) append("\n${if (areaMode) "المحيط" else "الطول"}: ${Units.length(length)}")
                        if (areaMode && area > 0) append("\nالمساحة: ${Units.area(area)}")
                        append("\n(قياس جيوديسي على WGS84)")
                    }, style = MaterialTheme.typography.bodySmall)
                    if ((areaMode && pts.size >= 3) || (!areaMode && pts.size >= 2))
                        FilledTonalButton(onClick = { vm.saveMeasurement(coords, areaMode, length, area); pts = emptyList(); measuring = false }) { Text("💾 حفظ كطبقة") }
                }
            }
        }

        // لوحة التحرير
        editingLayer?.let { el ->
            EditPanel(vm, el, center?.let { Coordinate(it.longitude, it.latitude) }, editMode, { editMode = it }, draft, { draft = it }, drawOp, { drawOp = it },
                Modifier.align(Alignment.BottomCenter).padding(bottom = 52.dp))
        }

        // شريط الإحداثيات
        center?.let { c ->
            val u = try { val d = Crs.utmFor(c.longitude, c.latitude); val r = Crs.converter(Crs.WGS84, d)(c.longitude, c.latitude); "UTM ${d.name.substringAfter("UTM zone ")}: E ${String.format(Locale.US, "%.1f", r[0])}  N ${String.format(Locale.US, "%.1f", r[1])}" } catch (e: Exception) { "" }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xCC0B3B46)).padding(6.dp)) {
                Text("${String.format(Locale.US, "%.6f", c.latitude)}, ${String.format(Locale.US, "%.6f", c.longitude)}   •   تكبير ${String.format(Locale.US, "%.1f", zoom)}", color = Color.White, style = MaterialTheme.typography.bodySmall)
                if (u.isNotEmpty()) Text(u, color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
            // علامة مركز الخريطة
            Box(Modifier.align(Alignment.Center).size(18.dp).background(Color(0x44FFFFFF), CircleShape))
        }
    }

    if (showLayers) {
        ModalBottomSheet(onDismissRequest = { showLayers = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            LayersPanel(vm, { picker.launch(arrayOf("*/*")) }, { showLayers = false })
        }
    }
    identified?.let { list ->
        AlertDialog(
            onDismissRequest = { identified = null }, title = { Text("خصائص المعلم") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { list.forEach { (k, v) -> Text("$k: $v", style = MaterialTheme.typography.bodyMedium); HorizontalDivider(Modifier.padding(vertical = 3.dp)) } } },
            confirmButton = { TextButton(onClick = { identified = null }) { Text("إغلاق") } },
        )
    }
}

@Composable
private fun MapBtn(text: String, onClick: () -> Unit) {
    Button(onClick = onClick, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text(text, style = MaterialTheme.typography.labelMedium) }
}

@Composable
fun LayersPanel(vm: AppViewModel, onImport: () -> Unit, onClose: () -> Unit = {}) {
    var rename by remember { mutableStateOf<LayerInfo?>(null) }
    var delete by remember { mutableStateOf<LayerInfo?>(null) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text("الطبقات (الأعلى في القائمة يُرسم فوق)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        Button(onClick = onImport, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) { Text("📥 استيراد ملفات (Shapefile / GeoJSON / KML / KMZ / GPX / CSV / XLSX / GPKG / ZIP)") }
        OutlinedButton(onClick = { vm.showCreateLayer = true; onClose() }, modifier = Modifier.fillMaxWidth()) { Text("＋ طبقة جديدة (نقاط / خطوط / مضلعات / جدول)") }
        if (vm.layers.isEmpty()) Text("لا توجد طبقات بعد.", color = Color.Gray)
        // الترتيب في القاعدة تصاعدي (الأخير يُرسم فوق)؛ نعرض معكوساً ليوافق ما يتوقعه المستخدم
        vm.layers.reversed().forEach { l ->
            Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = l.visible, onCheckedChange = { vm.setVisible(l.table, it) })
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(l.name, fontWeight = FontWeight.Bold)
                            Text("${l.kind.ar} • ${l.count} معلم • ${l.crsNote}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                            if (l.source.isNotEmpty()) Text("المصدر: ${l.source}", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        }
                        Box(Modifier.size(22.dp).background(Color(android.graphics.Color.parseColor(l.color)), CircleShape))
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { vm.moveLayer(l.table, 1) }) { Text("⬆") }
                        TextButton(onClick = { vm.moveLayer(l.table, -1) }) { Text("⬇") }
                        if (l.bounds != null) TextButton(onClick = { vm.zoomToLayer(l) }) { Text("🎯 تكبير") }
                        TextButton(onClick = { vm.showTable(l) }) { Text("📋 الجدول") }
                        TextButton(onClick = { vm.startEditing(l.table); onClose() }) { Text("✏️ تحرير") }
                        TextButton(onClick = { rename = l }) { Text("✏️ اسم") }
                        TextButton(onClick = { vm.duplicateLayer(l.table) }) { Text("⧉ نسخ") }
                        TextButton(onClick = { vm.exportDialogLayer = l }) { Text("⤓ تصدير") }
                        TextButton(onClick = { delete = l }) { Text("🗑 حذف", color = Color.Red) }
                    }
                    if (l.kind != GeomKind.NONE) {
                        var op by remember(l.opacity) { mutableStateOf(l.opacity.toFloat()) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("الشفافية", style = MaterialTheme.typography.bodySmall)
                            Slider(value = op, onValueChange = { op = it }, onValueChangeFinished = { vm.setOpacity(l.table, op.toDouble()) }, valueRange = 0.1f..1f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GeoPackage.PALETTE.forEach { c -> Box(Modifier.size(28.dp).background(Color(android.graphics.Color.parseColor(c)), CircleShape).clickable { vm.setColor(l.table, c) }) }
                        }
                    }
                }
            }
        }
        Box(Modifier.padding(16.dp))
    }
    rename?.let { l -> NameDialog("إعادة تسمية الطبقة", "الاسم", l.name, { rename = null }) { vm.renameLayer(l.table, it); rename = null } }
    delete?.let { l -> ConfirmDialog("حذف الطبقة «${l.name}» من المشروع؟ (الملف الأصلي لن يتأثر)", { delete = null }) { vm.deleteLayer(l.table); delete = null } }
}
