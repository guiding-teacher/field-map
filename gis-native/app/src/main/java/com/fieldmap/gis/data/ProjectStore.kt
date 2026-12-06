package com.fieldmap.gis.data

import com.fieldmap.gis.domain.ProjectMeta
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * مجلد لكل مشروع: project.gpkg (البيانات) + project.json (الاسم والتواريخ).
 * كل شيء محلي داخل مساحة التطبيق الخاصة؛ لا يرفع أي شيء لخادم.
 */
class ProjectStore(private val root: File) {
    init { root.mkdirs() }

    private fun dir(id: String) = File(root, id)
    fun gpkgFile(id: String) = File(dir(id), "project.gpkg")
    private fun metaFile(id: String) = File(dir(id), "project.json")

    private fun read(id: String): ProjectMeta? = try {
        val j = JSONObject(metaFile(id).readText())
        ProjectMeta(id, j.getString("name"), j.getLong("created"), j.getLong("modified"), dir(id).listFiles()?.sumOf { it.length() } ?: 0L)
    } catch (e: Exception) { null }

    private fun write(id: String, name: String, created: Long, modified: Long) {
        // كتابة ذرية: ملف مؤقت ثم إعادة تسمية
        val tmp = File(dir(id), "project.json.tmp")
        tmp.writeText(JSONObject().put("name", name).put("created", created).put("modified", modified).toString())
        if (!tmp.renameTo(metaFile(id))) { metaFile(id).writeText(tmp.readText()); tmp.delete() }
    }

    fun list(): List<ProjectMeta> = (root.listFiles() ?: emptyArray()).filter { it.isDirectory }.mapNotNull { read(it.name) }.sortedByDescending { it.modified }

    fun get(id: String): ProjectMeta? = read(id)

    fun create(name: String): ProjectMeta {
        val id = UUID.randomUUID().toString()
        dir(id).mkdirs()
        val t = System.currentTimeMillis()
        write(id, name.trim().ifEmpty { "مشروع جديد" }, t, t)
        GeoPackage.open(gpkgFile(id)).use { it.setMeta("created_by", "MassahGIS"); it.setMeta("crs", "EPSG:4326"); it.log("إنشاء المشروع", name) }
        return read(id)!!
    }

    fun rename(id: String, name: String) {
        val m = read(id) ?: return
        write(id, name.trim().ifEmpty { m.name }, m.created, System.currentTimeMillis())
    }

    fun touch(id: String) { read(id)?.let { write(id, it.name, it.created, System.currentTimeMillis()) } }

    /** نسخ المشروع كاملاً (حفظ باسم آخر). يجب إغلاق قاعدة المشروع المفتوحة قبل النسخ */
    fun duplicate(id: String, newName: String): ProjectMeta {
        val m = read(id) ?: throw IllegalArgumentException("المشروع غير موجود")
        val nid = UUID.randomUUID().toString()
        dir(nid).mkdirs()
        gpkgFile(id).copyTo(gpkgFile(nid))
        val t = System.currentTimeMillis()
        write(nid, newName.trim().ifEmpty { m.name + " (نسخة)" }, t, t)
        GeoPackage.open(gpkgFile(nid)).use { it.log("نسخ من مشروع", m.name) }
        return read(nid)!!
    }

    fun delete(id: String) { dir(id).deleteRecursively() }
}
