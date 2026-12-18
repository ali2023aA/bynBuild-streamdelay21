package app.streamdelay

import org.w3c.dom.Element
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

data class Channel(val name: String, val url: String)

private val URL_RE = Regex("""https?://[^\s"'<>\])]+""", RegexOption.IGNORE_CASE)
private val GENERIC_NAME = Regex("""^(url|link|stream|src|file\d*)$""", RegexOption.IGNORE_CASE)

private fun hostOf(u: String): String = try {
    val x = URI(u)
    val last = (x.path ?: "").split('/').lastOrNull { it.isNotEmpty() }
    (x.host ?: u) + (if (last != null) "/$last" else "")
} catch (e: Exception) {
    u
}

private fun dedupe(list: List<Channel>): List<Channel> {
    val seen = HashSet<String>()
    return list.filter { seen.add(it.url) }
}

/** Reads channels from M3U, CFG, TXT or XML text. */
fun parseList(text: String, filename: String): List<Channel> {
    val out = ArrayList<Channel>()
    val trimmed = text.trimStart()
    val looksXml = filename.endsWith(".xml", true) || trimmed.startsWith("<?xml") || trimmed.startsWith("<")
    if (looksXml) {
        try {
            val factory = DocumentBuilderFactory.newInstance()
            val doc = factory.newDocumentBuilder().parse(text.byteInputStream(Charsets.UTF_8))
            val all = doc.getElementsByTagName("*")
            for (i in 0 until all.length) {
                val el = all.item(i) as? Element ?: continue
                var url: String? = null
                val attrs = el.attributes
                for (j in 0 until attrs.length) {
                    val v = attrs.item(j).nodeValue.trim()
                    if (v.startsWith("http", true) && URL_RE.matchEntire(v) != null) {
                        url = v
                        break
                    }
                }
                if (url == null && el.getElementsByTagName("*").length == 0) {
                    val t = el.textContent.trim()
                    if (URL_RE.matchEntire(t) != null) url = t
                }
                if (url != null) {
                    val parent = el.parentNode as? Element
                    var nm = el.getAttribute("title").ifEmpty { el.getAttribute("name") }
                    if (nm.isEmpty() && parent != null) {
                        for (tag in arrayOf("title", "name", "channel")) {
                            val nodes = parent.getElementsByTagName(tag)
                            if (nodes.length > 0 && nodes.item(0) !== el) {
                                nm = nodes.item(0).textContent.trim()
                                break
                            }
                        }
                        if (nm.isEmpty()) nm = parent.getAttribute("name")
                    }
                    out.add(Channel(nm.trim().ifEmpty { hostOf(url) }, url))
                }
            }
        } catch (e: Exception) {
            // fall through to line parsing
        }
        if (out.isNotEmpty()) return dedupe(out)
    }

    var pending = ""
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#EXTINF", true)) {
            val tvg = Regex("""tvg-name="([^"]*)"""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1) ?: ""
            val afterComma = line.substringAfter(',', "").trim()
            pending = afterComma.ifEmpty { tvg }
            continue
        }
        if (line.startsWith("#") || line.startsWith(";")) continue
        val m = URL_RE.find(line) ?: continue
        var nm = line.substring(0, m.range.first)
            .trimEnd('=', '|', ',', ';', ':', ' ', '\t')
            .trim('"', '\'', ' ')
        if (GENERIC_NAME.matches(nm)) nm = ""
        out.add(Channel(nm.ifEmpty { pending }.ifEmpty { hostOf(m.value) }, m.value))
        pending = ""
    }
    return dedupe(out)
}
