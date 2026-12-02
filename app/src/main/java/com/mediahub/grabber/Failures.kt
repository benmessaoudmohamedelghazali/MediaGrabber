package com.mediahub.grabber

/**
 * Turns whatever the engine threw into one plain-English sentence.
 *
 * The v1.4.1 device screenshots showed dialog titles like "Could not read link —
 * CanceledException (12.147s)" and "Raw error — CanceledException:". Those are
 * our own internal signals leaking into the UI. Nothing in the UI may ever show
 * an exception class name again: every path goes through [explain].
 */
object Failures {

    /** Short headline for a dialog title. */
    fun headline(e: Throwable): String = when {
        isTimeout(e) -> "Took too long"
        isCancel(e) -> "Stopped"
        isUnreadable(e) -> "Could not read this link"
        looks(e, "sign in", "not a bot", "login required", "confirm you") ->
            "Needs a sign-in check"
        looks(e, "unavailable", "private", "removed", "404", "not found") ->
            "This video is not available"
        looks(e, "unsupported url", "no video formats", "is not a valid url") ->
            "This link is not supported"
        looks(e, "geo", "country", "region") -> "Blocked in your region"
        looks(e, "memory", "outofmemory") -> "Phone ran out of memory"
        looks(e, "resolve host", "unable to connect", "network", "timed out",
              "connection", "ssl", "econnreset", "handshake") -> "No usable connection"
        else -> "Could not read this link"
    }

    /** The sentence shown under the headline. Always actionable, never jargon. */
    fun explain(e: Throwable): String = when {
        isTimeout(e) ->
            "Your connection did not reach the site in time. Try again on Wi-Fi, " +
                "or tap Download anyway — the preset qualities do not need this read."
        isCancel(e) -> "You stopped this read."
        isUnreadable(e) ->
            "The site answered with something the app could not understand. " +
                "Trying again usually fixes it."
        looks(e, "sign in", "not a bot", "login required", "confirm you") ->
            "The site wants to confirm you are a real person before sharing the " +
                "quality list. Open the video in a browser once, then try again."
        looks(e, "unavailable", "private", "removed", "404", "not found") ->
            "It may be private, deleted, or restricted to paying members."
        looks(e, "unsupported url", "no video formats", "is not a valid url") ->
            "Copy the link straight from the app's Share menu and paste it here."
        looks(e, "geo", "country", "region") ->
            "The uploader or the site does not allow this video where you are."
        looks(e, "memory", "outofmemory") ->
            "Close a few apps and try again."
        looks(e, "resolve host", "unable to connect", "network", "timed out",
              "connection", "ssl", "econnreset", "handshake") ->
            "Check mobile data or Wi-Fi and try again. The quality presets still " +
                "work while the exact list is unavailable."
        else -> "Something went wrong while reading this link. Try again in a moment."
    }

    /** Technical one-liner for the "Details" dialog only. */
    fun rawFor(e: Throwable): String =
        "${e.javaClass.simpleName}: ${e.message ?: "(no message)"}"

    private fun isTimeout(e: Throwable) =
        e is java.util.concurrent.TimeoutException ||
            (e.message ?: "").contains("timeout", true) ||
            (e.message ?: "").contains("took too long", true)

    private fun isCancel(e: Throwable) =
        e is kotlinx.coroutines.CancellationException ||
            e is java.util.concurrent.CancellationException ||
            e is InterruptedException

    private fun isUnreadable(e: Throwable) =
        e is org.json.JSONException ||
            (e.message ?: "").contains("CanceledException") ||
            (e.message ?: "").contains("JSON", true) ||
            (e.message ?: "").contains("no data", true) ||
            (e.message ?: "").contains("End of input", true)

    private fun looks(e: Throwable, vararg needles: String): Boolean {
        val m = (e.message ?: "").lowercase()
        return needles.any { m.contains(it) }
    }
}
