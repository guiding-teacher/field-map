package com.fieldmap.gis.gis

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream

/** شجرة XML مبسطة لقراءة KML وGPX (الأسماء بلا بادئة النطاق) */
class XNode(val name: String, val attrs: Map<String, String>) {
    val kids = ArrayList<XNode>()
    val text = StringBuilder()
    fun child(n: String): XNode? = kids.firstOrNull { it.name == n }
    fun children(n: String): List<XNode> = kids.filter { it.name == n }
    fun txt(): String = text.toString().trim()
    fun childText(n: String): String? = child(n)?.txt()?.takeIf { it.isNotEmpty() }
    /** كل الأحفاد باسم معين */
    fun deep(n: String, out: MutableList<XNode> = ArrayList()): List<XNode> {
        for (k in kids) { if (k.name == n) out.add(k); k.deep(n, out) }
        return out
    }
}

object XmlDom {
    fun parse(bytes: ByteArray): XNode {
        val p = XmlPullParserFactory.newInstance().newPullParser()
        p.setInput(ByteArrayInputStream(bytes), null)
        val stack = ArrayList<XNode>()
        var root: XNode? = null
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val at = HashMap<String, String>()
                    for (i in 0 until p.attributeCount) at[p.getAttributeName(i).substringAfter(':')] = p.getAttributeValue(i)
                    val n = XNode(p.name.substringAfter(':'), at)
                    stack.lastOrNull()?.kids?.add(n)
                    if (root == null) root = n
                    stack.add(n)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> stack.lastOrNull()?.text?.append(p.text)
                XmlPullParser.END_TAG -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
            }
            ev = p.nextToken()
        }
        return root ?: throw IllegalArgumentException("ملف XML فارغ")
    }
}
