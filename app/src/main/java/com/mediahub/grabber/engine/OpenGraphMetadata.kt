package com.mediahub.grabber.engine

/**
 * Small, bounded Open Graph meta parser.
 *
 * Providers are inconsistent about attribute order: both
 * <meta property="og:image" content="..."> and
 * <meta content="..." property="og:image"> are common.
 * This parser accepts either order without evaluating HTML or loading a WebView.
 */
internal object OpenGraphMetadata {
    private val tagPattern = Regex("""<meta\\b[^>]*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val attributePattern = Regex(
        """([A-Za-z_:][A-Za-z0-9_.:-]*)\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s>]+))""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun content(html: String, property: String): String? {
        if (html.isEmpty() || html.length > 512 * 1024 || property.isBlank()) return null
        for (match in tagPattern.findAll(html).take(512)) {
            val attributes = HashMap<String, String>()
            for (attribute in attributePattern.findAll(match.value)) {
                val key = attribute.groupValues[1].lowercase(java.util.Locale.ROOT)
                val value = sequenceOf(
                    attribute.groups[2]?.value,
                    attribute.groups[3]?.value,
                    attribute.groups[4]?.value
                ).firstOrNull { it != null }.orEmpty()
                attributes[key] = value
            }
            val key = attributes["property"] ?: attributes["name"] ?: continue
            if (!key.equals(property, ignoreCase = true)) continue
            val value = attributes["content"]?.trim().orEmpty()
            if (value.isEmpty()) return null
            return decodeEntities(value)
        }
        return null
    }

    private fun decodeEntities(value: String): String = value
        .replace("&amp;", "&", ignoreCase = true)
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}
