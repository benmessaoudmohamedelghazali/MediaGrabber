package com.mediahub.grabber

/** Drop complete URLs, including signed paths, queries, fragments and userinfo. */
object DiagnosticRedaction {
    private val urls = Regex("(?i)(?:https?|ftp)://[^\\s<>\\\"']+")
    private val headers = Regex("(?im)\\b(authorization|proxy-authorization|cookie|set-cookie)\\s*[:=]\\s*[^\\r\\n]*")
    private val secrets = Regex("(?i)(authorization|cookie|token|password|api[_-]?key)\\s*[:=]\\s*[^\\s,;]+")
    fun redact(text: String): String = secrets.replace(headers.replace(urls.replace(text, "[link redacted]")) { "${it.groupValues[1]}=[redacted]" }) {
        "${it.groupValues[1]}=[redacted]"
    }
}
