package com.fieldmap.gis.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fieldmap.gis.domain.GeomKind
import com.fieldmap.gis.gis.Crs
import com.fieldmap.gis.gis.Geo
import com.fieldmap.gis.gis.Units

@Composable
fun NameDialog(title: String, label: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var t by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(value = t, onValueChange = { t = it }, label = { Text(label) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { if (t.isNotBlank()) onOk(t.trim()) }) { Text("موافق") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}

@Composable
fun ConfirmDialog(text: String, onDismiss: () -> Unit, onOk: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, text = { Text(text) },
        confirmButton = { TextButton(onClick = onOk) { Text("نعم") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}

@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("مَسّاح GIS الوطني") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("مشروع مجاني مفتوح لخدمة العلم. بياناتك تُخزَّن على جهازك فقط ولا تُرفع لأي خادم. الإنترنت يُستخدم لبلاطات خريطة الأساس فقط.\n")
                Text("المكتبات (ترخيصها في docs/LICENSES.md):", fontWeight = FontWeight.Bold)
                Text("• MapLibre Native 11.5.2 — BSD-2\n• JTS 1.20.0 — EPL-2.0/EDL-1.0\n• PROJ4J 1.3.0 — Apache-2.0\n• GeographicLib-Java 2.0 — MIT\n• Jetpack Compose — Apache-2.0\n\nالمرحلة الحالية: A (المشاريع، الخريطة، الاستيراد، إدارة الطبقات، القياس).\nبيانات خريطة الأساس: © مساهمو OpenStreetMap.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

/** طبقة تراكب عامة: التقدم، الرسائل، معاينة الاستيراد، السجل، الجدول، وطلبات التصدير */
@Composable
fun Overlays(vm: AppViewModel) {
    val ctx = LocalContext.current
    LaunchedEffect(vm.message) { vm.message?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); vm.message = null } }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { vm.completeExport(it) }
    LaunchedEffect(vm.exportRequest) { vm.exportRequest?.let { saver.launch(it.fileName) } }

    vm.busy?.let { label ->
        Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
            Card { Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.width(28.dp)); Text("  $label") } }
        }
    }
    vm.importItems?.let { ImportDialog(vm, it) }
    vm.logs?.let { l ->
        AlertDialog(
            onDismissRequest = { vm.logs = null }, title = { Text("سجل العمليات") },
            text = { LazyColumn { items(l) { e -> Text("${e.time.replace('T', ' ').take(19)}\n${e.op}: ${e.details}", style = MaterialTheme.typography.bodySmall); HorizontalDivider(Modifier.padding(vertical = 4.dp)) } } },
            confirmButton = { TextButton(onClick = { vm.logs = null }) { Text("إغلاق") } },
        )
    }
    vm.table?.let { TableDialog(vm, it) }
}

@Composable
fun CrsPicker(selected: Crs.Def?, onPick: (Crs.Def) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(selected?.toString() ?: "⚠️ اختر نظام الإحداثيات", color = if (selected == null) Color.Red else Color.Unspecified) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Crs.all.forEach { c -> DropdownMenuItem(text = { Text(c.toString()) }, onClick = { open = false; onPick(c) }) }
        }
    }
}

@Composable
fun ImportDialog(vm: AppViewModel, items: List<ImportItem>) {
    Dialog(onDismissRequest = { vm.cancelImport() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(14.dp)) {
                Text("معاينة الاستيراد", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    vm.importErrors.forEach { Text("❌ $it", color = Color(0xFFB91C1C), style = MaterialTheme.typography.bodySmall) }
                    if (items.isEmpty()) Text("لا توجد طبقات صالحة للإضافة.")
                    items.forEachIndexed { i, it ->
                        Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Column(Modifier.padding(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = it.include, onCheckedChange = { c -> vm.updateImportItem(i, it.copy(include = c)) })
                                    OutlinedTextField(value = it.name, onValueChange = { n -> vm.updateImportItem(i, it.copy(name = n)) }, singleLine = true, modifier = Modifier.weight(1f))
                                }
                                Text("${it.layer.kind.ar} • ${it.layer.features.size} معلم • المصدر: ${it.layer.source}", style = MaterialTheme.typography.bodySmall)
                                Text("الحقول: " + (it.layer.fields.take(10).joinToString("، ") { f -> f.name }.ifEmpty { "—" }) + if (it.layer.fields.size > 10) " … (${it.layer.fields.size})" else "", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                if (it.layer.kind != GeomKind.NONE) {
                                    Text("نظام الإحداثيات الأصلي:", style = MaterialTheme.typography.bodySmall)
                                    CrsPicker(it.crs) { c -> vm.updateImportItem(i, it.copy(crs = c)) }
                                    Text("سيُحوَّل إلى WGS84 عند الإضافة (تحويل فعلي للإحداثيات).", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                }
                                it.layer.warnings.forEach { w -> Text("⚠️ $w", color = Color(0xFFB45309), style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.confirmImport() }, enabled = items.any { it.include }, modifier = Modifier.weight(1f)) { Text("إضافة للمشروع") }
                    OutlinedButton(onClick = { vm.cancelImport() }, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                }
            }
        }
    }
}

/** جدول الخصائص (قراءة) مع مساحة/طول محسوبين جيوديسياً */
@Composable
fun TableDialog(vm: AppViewModel, t: TableData) {
    Dialog(onDismissRequest = { vm.table = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("📋 ${t.layer.name} — ${t.layer.count} سجل" + if (t.truncated) " (أول 1000)" else "", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    TextButton(onClick = { vm.table = null }) { Text("إغلاق") }
                }
                val spatial = t.layer.kind != GeomKind.NONE
                val extra = when (t.layer.kind) { GeomKind.POLYGON -> "المساحة م²"; GeomKind.LINE -> "الطول م"; else -> null }
                val w = 130.dp
                Box(Modifier.horizontalScroll(rememberScrollState())) {
                    Column {
                        Row(Modifier.background(MaterialTheme.colorScheme.primaryContainer)) {
                            Text("#", Modifier.width(60.dp).padding(6.dp), fontWeight = FontWeight.Bold)
                            if (extra != null) Text(extra, Modifier.width(w).padding(6.dp), fontWeight = FontWeight.Bold)
                            t.layer.fields.forEach { Text(it.name, Modifier.width(w).padding(6.dp), fontWeight = FontWeight.Bold, maxLines = 1) }
                        }
                        LazyColumn {
                            items(t.rows) { f ->
                                Row {
                                    Text("${f.id}", Modifier.width(60.dp).padding(6.dp), style = MaterialTheme.typography.bodySmall)
                                    if (extra != null) {
                                        val v = f.geom?.let { g -> if (t.layer.kind == GeomKind.POLYGON) Geo.area(g) else Geo.length(g) }
                                        Text(v?.let { String.format(java.util.Locale.US, "%,.2f", it) } ?: "", Modifier.width(w).padding(6.dp), style = MaterialTheme.typography.bodySmall)
                                    }
                                    t.layer.fields.forEach { fd -> Text(f.attrs[fd.name]?.toString() ?: "", Modifier.width(w).padding(6.dp), maxLines = 2, style = MaterialTheme.typography.bodySmall) }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
                if (!spatial) Text("جدول بلا هندسة", color = Color.Gray)
            }
        }
    }
}
