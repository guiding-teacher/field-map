package com.fieldmap.gis.data

import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.io.ByteOrderValues
import org.locationtech.jts.io.WKBReader
import org.locationtech.jts.io.WKBWriter

/** ترميز الهندسة بصيغة GeoPackage Binary (OGC 12-128r18 §2.1.3) — منطق خالص قابل للاختبار */
object GpkgGeom {
    fun encode(g: Geometry?, srid: Int): ByteArray {
        val empty = g == null || g.isEmpty
        val wkb = if (g == null || g.isEmpty) ByteArray(0) else WKBWriter(2, ByteOrderValues.LITTLE_ENDIAN).write(g)
        val env = if (empty) 0 else 32
        val out = ByteArray(8 + env + wkb.size)
        out[0] = 'G'.code.toByte(); out[1] = 'P'.code.toByte(); out[2] = 0
        // bit0: little-endian، bits1-3: نوع المغلف (1=XY)، bit4: فارغ
        out[3] = (1 or (if (empty) 16 else 2)).toByte()
        for (i in 0..3) out[4 + i] = ((srid shr (8 * i)) and 0xFF).toByte()
        if (!empty) {
            val e = g!!.envelopeInternal
            val vals = doubleArrayOf(e.minX, e.maxX, e.minY, e.maxY)
            for (k in 0..3) {
                val bits = java.lang.Double.doubleToLongBits(vals[k])
                for (i in 0..7) out[8 + k * 8 + i] = ((bits shr (8 * i)) and 0xFF).toByte()
            }
            System.arraycopy(wkb, 0, out, 8 + env, wkb.size)
        }
        return out
    }

    fun decode(b: ByteArray?): Geometry? {
        if (b == null || b.size < 8 || b[0] != 'G'.code.toByte() || b[1] != 'P'.code.toByte()) return null
        val flags = b[3].toInt()
        if ((flags shr 4) and 1 == 1) return null // فارغ
        val envSize = when ((flags shr 1) and 7) { 0 -> 0; 1 -> 32; 2, 3 -> 48; 4 -> 64; else -> return null }
        return WKBReader().read(b.copyOfRange(8 + envSize, b.size))
    }
}
