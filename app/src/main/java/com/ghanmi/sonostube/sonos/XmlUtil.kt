package com.ghanmi.sonostube.sonos

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

object XmlUtil {

    fun escape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun local(name: String?): String = name?.substringAfterLast(':') ?: ""

    private fun newParser(xml: String): XmlPullParser {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(StringReader(xml))
        return p
    }

    /**
     * Returns the text of every leaf element in the document, keyed by local name
     * (first occurrence wins). Ideal for SOAP responses such as GetPositionInfo.
     */
    fun leafValues(xml: String): Map<String, String> {
        val out = HashMap<String, String>()
        val p = newParser(xml)
        var current: String? = null
        val text = StringBuilder()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    current = local(p.name); text.setLength(0)
                }
                XmlPullParser.TEXT -> if (current != null) text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val n = local(p.name)
                    if (current == n && !out.containsKey(n)) out[n] = text.toString()
                    current = null; text.setLength(0)
                }
            }
            event = p.next()
        }
        return out
    }

    /** First text value of a tag by local name, or null. */
    fun firstTag(xml: String, tag: String): String? = try {
        leafValues(xml)[tag]
    } catch (e: Exception) {
        null
    }

    /** Parses a DIDL-Lite document into entries. [baseUrl] resolves relative album art. */
    fun parseDidl(didl: String, baseUrl: String): List<MediaEntry> {
        if (didl.isBlank()) return emptyList()
        val result = ArrayList<MediaEntry>()
        val p = newParser(didl)
        var depth = 0
        var inEntry = false
        var entryDepth = 0
        var isContainer = false
        var id = ""
        var title = ""; var artist = ""; var album = ""; var art: String? = null
        var uri = ""; var resMd = ""; var upnpClass = ""
        var tag = ""
        val text = StringBuilder()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    depth++
                    val n = local(p.name)
                    if (!inEntry && (n == "item" || n == "container")) {
                        inEntry = true; entryDepth = depth; isContainer = n == "container"
                        id = p.getAttributeValue(null, "id") ?: ""
                        title = ""; artist = ""; album = ""; art = null; uri = ""; resMd = ""; upnpClass = ""
                    } else if (inEntry) {
                        tag = n; text.setLength(0)
                    }
                }
                XmlPullParser.TEXT -> if (inEntry && tag.isNotEmpty()) text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val n = local(p.name)
                    if (inEntry && depth == entryDepth) {
                        result += MediaEntry(
                            id = id, title = title, artist = artist, album = album,
                            artUrl = art?.let { absolute(it, baseUrl) }, uri = uri,
                            metadata = resMd, isContainer = isContainer, upnpClass = upnpClass,
                        )
                        inEntry = false
                    } else if (inEntry) {
                        val v = text.toString().trim()
                        when (n) {
                            "title" -> if (title.isEmpty()) title = v
                            "creator", "albumArtist" -> if (artist.isEmpty()) artist = v
                            "artist" -> if (artist.isEmpty()) artist = v
                            "album" -> if (album.isEmpty()) album = v
                            "albumArtURI" -> if (art == null && v.isNotEmpty()) art = v
                            "res" -> if (uri.isEmpty()) uri = v
                            "resMD" -> resMd = v
                            "class" -> upnpClass = v
                        }
                        tag = ""; text.setLength(0)
                    }
                    depth--
                }
            }
            event = p.next()
        }
        return result
    }

    fun absolute(url: String, baseUrl: String): String =
        if (url.startsWith("http://") || url.startsWith("https://")) url
        else baseUrl.trimEnd('/') + "/" + url.trimStart('/')

    /** "0:03:25" or "03:25" -> milliseconds. "NOT_IMPLEMENTED" -> 0 */
    fun parseDuration(s: String?): Long {
        if (s.isNullOrBlank()) return 0
        val parts = s.split(":").mapNotNull { it.substringBefore('.').toLongOrNull() }
        if (parts.isEmpty()) return 0
        var secs = 0L
        for (part in parts) secs = secs * 60 + part
        return secs * 1000
    }

    fun formatDuration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return "%d:%02d:%02d".format(h, m, s)
    }
}
