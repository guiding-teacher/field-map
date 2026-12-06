package com.fieldmap.gis.domain

import com.fieldmap.gis.gis.Crs
import org.locationtech.jts.geom.Geometry

/** أنواع الحقول المدعومة وما يقابلها في SQLite */
enum class FieldType(val sql: String) { TEXT("TEXT"), INTEGER("INTEGER"), REAL("REAL"), DATE("TEXT"), BOOL("INTEGER") }

data class FieldDef(val name: String, val type: FieldType)

enum class GeomKind(val ar: String) { POINT("نقاط"), LINE("خطوط"), POLYGON("مضلعات"), NONE("جدول") }

/** معلم واحد: هندسة (قد تكون فارغة للجداول) وخصائص */
class Feature(val id: Long, val geom: Geometry?, val attrs: Map<String, Any?>)

/** ناتج قراءة ملف قبل إضافته للمشروع. الإحداثيات بنظام [crs] الأصلي حتى يؤكد المستخدم */
class ParsedLayer(
    val name: String,
    val kind: GeomKind,
    val fields: List<FieldDef>,
    val features: List<Feature>,
    val crs: Crs.Def?,
    val source: String,
    val warnings: List<String> = emptyList(),
)

data class LayerInfo(
    val table: String,
    val name: String,
    val kind: GeomKind,
    val fields: List<FieldDef>,
    val count: Int,
    val visible: Boolean,
    val opacity: Double,
    val color: String,
    val order: Int,
    val source: String,
    val crsNote: String,
    /** minX, minY, maxX, maxY بدرجات WGS84 */
    val bounds: List<Double>?,
)

data class ProjectMeta(val id: String, val name: String, val created: Long, val modified: Long, val sizeBytes: Long)

/** صف في سجل العمليات */
data class LogEntry(val time: String, val op: String, val details: String)
