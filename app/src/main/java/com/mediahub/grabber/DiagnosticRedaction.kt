package com.mediahub.grabber

/** Redact URLs, private Android paths, credential material, and literal IP addresses. */
object DiagnosticRedaction {
    private val urls = Regex("(?i)(?:https?|ftp)://[^\\s<>\\\"']+")
    private val headers = Regex("(?im)\\b(authorization|proxy-authorization|cookie|set-cookie)\\s*[:=]\\s*[^\\r\\n]*")
    private val secrets = Regex("(?i)(authorization|cookie|token|password|api[_-]?key)\\s*[:=]\\s*[^\\s,;]+")
    private val localPaths = Regex("""(?i)(?<![\w:])/(?:data|storage|sdcard|mnt)/[^\s,;<>]+""")
    private val ipv4 = Regex("(?<![\\w.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![\\w.])")
    private val ipv6 = Regex("(?i)(?<![\\w:])(?:[0-9a-f]{0,4}:){2,}[0-9a-f:.%]*")
    private fun addresses(text: String): String {
        val v4 = ipv4.replace(text) { match ->
            if (match.value.split('.').all { (it.toIntOrNull() ?: 999) in 0..255 }) "[address redacted]" else match.value
        }
        return ipv6.replace(v4) { if (it.value.contains("::") || it.value.count { c -> c == ':' } >= 3) "[address redacted]" else it.value }
    }
    fun redact(text: String): String {
        val withoutLinks = urls.replace(text, "[link redacted]")
        val withoutPaths = localPaths.replace(withoutLinks, "[path redacted]")
        val withoutAddresses = addresses(withoutPaths)
        val withoutHeaders = headers.replace(withoutAddresses) { "${it.groupValues[1]}=[redacted]" }
        return secrets.replace(withoutHeaders) { "${it.groupValues[1]}=[redacted]" }
    }
}
