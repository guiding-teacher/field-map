package com.fieldmap.gis.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fieldmap.gis.domain.ProjectMeta
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed interface PDlg {
    data object New : PDlg
    data class Rename(val p: ProjectMeta) : PDlg
    data class Copy(val p: ProjectMeta) : PDlg
    data class Delete(val p: ProjectMeta) : PDlg
    data object About : PDlg
}

fun sizeText(b: Long): String = when {
    b >= 1_048_576 -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
    b >= 1024 -> String.format(Locale.US, "%.0f KB", b / 1024.0)
    else -> "$b B"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(vm: AppViewModel) {
    var dlg by remember { mutableStateOf<PDlg?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("مَسّاح GIS", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.primary, titleContentColor = Color.White, actionIconContentColor = Color.White),
                actions = { TextButton(onClick = { dlg = PDlg.About }) { Text("ℹ️ حول", color = Color.White) } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(12.dp)) {
            Button(onClick = { dlg = PDlg.New }, modifier = Modifier.fillMaxWidth()) { Text("＋ مشروع جديد") }
            if (vm.projects.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("لا توجد مشاريع بعد.\nأنشئ مشروعاً ثم استورد Shapefile أو GeoJSON أو KML أو GPX أو CSV.\nكل بياناتك تبقى على جهازك.", color = Color.Gray)
                }
            }
            LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(vm.projects, key = { it.id }) { p ->
                    var menu by remember { mutableStateOf(false) }
                    Card(Modifier.fillMaxWidth().clickable { vm.openProject(p.id) }) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("${sizeText(p.sizeBytes)} • آخر تعديل ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(p.modified))}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                            }
                            Box {
                                TextButton(onClick = { menu = true }) { Text("⋮") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text("فتح") }, onClick = { menu = false; vm.openProject(p.id) })
                                    DropdownMenuItem(text = { Text("إعادة تسمية") }, onClick = { menu = false; dlg = PDlg.Rename(p) })
                                    DropdownMenuItem(text = { Text("نسخ / حفظ باسم آخر") }, onClick = { menu = false; dlg = PDlg.Copy(p) })
                                    DropdownMenuItem(text = { Text("تصدير GeoPackage (.gpkg)") }, onClick = { menu = false; vm.exportProject(p.id) })
                                    DropdownMenuItem(text = { Text("حذف") }, onClick = { menu = false; dlg = PDlg.Delete(p) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    when (val d = dlg) {
        PDlg.New -> NameDialog("مشروع جديد", "اسم المشروع", "", { dlg = null }) { vm.createProject(it); dlg = null }
        is PDlg.Rename -> NameDialog("إعادة تسمية", "الاسم الجديد", d.p.name, { dlg = null }) { vm.renameProject(d.p.id, it); dlg = null }
        is PDlg.Copy -> NameDialog("نسخ المشروع", "اسم النسخة", d.p.name + " (نسخة)", { dlg = null }) { vm.duplicateProject(d.p.id, it); dlg = null }
        is PDlg.Delete -> ConfirmDialog("حذف «${d.p.name}» نهائياً مع كل طبقاته؟", { dlg = null }) { vm.deleteProject(d.p.id); dlg = null }
        PDlg.About -> AboutDialog { dlg = null }
        null -> {}
    }
}
