package com.mediahub.grabber

import android.content.Context

/**
 * Value object for the four support methods the user asked to restore:
 * CCP (+clé), BaridiMob (via the 20-digit RIP), Ko-fi, and PayPal.
 * Pure formatting / URL normalization lives in the data class and companion.
 */
data class SupportDetails(
    val kofiUrl: String = "",
    val paypalUrl: String = "",
    val paypalEmail: String = "",
    val ccpNumber: String = "",
    val ccpKey: String = "",
    val rip: String = "",
    val holderName: String = ""
) {
    val ccpDigits: String get() = ccpNumber.filter { it.isDigit() }
    val ripDigits: String get() = rip.filter { it.isDigit() }

    val hasKofi: Boolean get() = isOpenableHttpsUrl(kofiUrl)
    val hasPaypalUrl: Boolean get() = isOpenableHttpsUrl(paypalUrl)
    val hasPaypal: Boolean get() = hasPaypalUrl || paypalEmail.contains('@')
    val hasCcp: Boolean get() = ccpDigits.isNotEmpty()
    val hasRip: Boolean get() = ripDigits.isNotEmpty()

    /** Value to open for PayPal: custom PayPal.me URL if set, else paypal.com. */
    val paypalOpenUrl: String get() = if (hasPaypalUrl) paypalUrl.trim() else "https://www.paypal.com/"

    /** Human-readable RIP grouped 3 5 10 2 (`007 99999 0043936110 35`). */
    val formattedRip: String
        get() {
            val d = ripDigits
            return if (d.length == 20) {
                "${d.substring(0, 3)} ${d.substring(3, 8)} ${d.substring(8, 18)} ${d.substring(18)}"
            } else rip.trim()
        }

    /** Value ready for copy/paste into Baridimob or banking apps (20 digits, no spaces). */
    val copyableRip: String get() = ripDigits.ifEmpty { rip.trim() }

    val ccpDisplay: String
        get() = when {
            ccpNumber.isBlank() -> ""
            ccpKey.isNotBlank() -> "${ccpNumber.trim()} clé ${ccpKey.trim()}"
            else -> ccpNumber.trim()
        }

    /** Raw CCP digits suitable for pasting into Baridimob / CCP fields. */
    val copyableCcp: String get() = ccpDigits.ifEmpty { ccpNumber.trim() }

    companion object {
        /**
         * Restored from the maintainer's pre-open-source `Support.kt` (v1.5.4, embedded in the app
         * before support values were moved to BuildConfig `support.properties`), `DONATIONS.md`,
         * and the official CI-built release BuildConfig.
         *
         * Kept in `SupportDetails` (used by the Settings Support UI) rather than mutating the `Support`
         * BuildConfig getters, so `DonationTest`'s open-source BuildConfig-default assertions still hold.
         */
        val DEFAULT = SupportDetails(
            kofiUrl = "https://ko-fi.com/elmohamed",
            paypalUrl = "",
            paypalEmail = "mohamedghazali637@gmail.com",
            ccpNumber = "0043936110",
            ccpKey = "32",
            rip = "00799999004393611035",
            holderName = ""
        )

        fun isOpenableHttpsUrl(value: String): Boolean {
            val v = value.trim()
            if (v.isEmpty() || v.any { it.isWhitespace() }) return false
            if (!v.startsWith("https://", ignoreCase = true)) return false
            val host = v.substring(8).substringBefore('/')
            return host.contains('.') && host.length >= 4 && !v.contains("REPLACE_ME")
        }

        /** Accepts bare domains like `paypal.me/foo` or `http://...`, normalizes to https, rejects unsafe schemes. */
        fun normalizeHttpsInput(raw: String): String {
            val trimmed = raw.trim().replace("\n", "").replace("\r", "").replace(" ", "")
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            val badSchemes = listOf("javascript:", "intent:", "file:", "content:", "data:", "vbscript:")
            if (badSchemes.any { lower.startsWith(it) }) return ""
            var v = trimmed
            if (v.lowercase().startsWith("http://")) v = "https://" + v.substring(7)
            if (!v.lowercase().startsWith("https://")) v = "https://$v"
            return v
        }

        fun fromBuildConfig(): SupportDetails = SupportDetails(
            kofiUrl = BuildConfig.SUPPORT_URL,
            paypalUrl = BuildConfig.SUPPORT_PAYPAL_URL,
            paypalEmail = "",
            ccpNumber = BuildConfig.SUPPORT_CCP_NUMBER,
            ccpKey = BuildConfig.SUPPORT_CCP_KEY,
            rip = BuildConfig.SUPPORT_RIP,
            holderName = Support.ACCOUNT_HOLDER
        )
    }
}

/**
 * On-device support overrides stored only in private app SharedPreferences (never sent anywhere).
 * By default `effective()` returns [SupportDetails.DEFAULT] overlaid with non-blank `BuildConfig` values
 * (so `support.properties` builds can override cleanly too). Once the user taps Save in "Edit support
 * details", their exact form values are stored and shown until they tap "Reset to defaults".
 */
object SupportPrefs {
    private const val FILE = "support_local_details"
    private const val K_SAVED = "saved_v1"
    private const val K_KOFI = "kofi"
    private const val K_PAYPAL = "paypal"
    private const val K_PAYPAL_EMAIL = "paypal_email"
    private const val K_CCP = "ccp"
    private const val K_CCP_KEY = "ccpKey"
    private const val K_RIP = "rip"
    private const val K_HOLDER = "holder"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun buildDefaults(): SupportDetails {
        val def = SupportDetails.DEFAULT
        val bc = SupportDetails.fromBuildConfig()
        return SupportDetails(
            kofiUrl = SupportDetails.normalizeHttpsInput(bc.kofiUrl).ifBlank { def.kofiUrl },
            paypalUrl = SupportDetails.normalizeHttpsInput(bc.paypalUrl).ifBlank { def.paypalUrl },
            paypalEmail = def.paypalEmail,
            ccpNumber = bc.ccpNumber.ifBlank { def.ccpNumber },
            ccpKey = bc.ccpKey.ifBlank { def.ccpKey },
            rip = bc.rip.ifBlank { def.rip },
            holderName = bc.holderName.ifBlank { def.holderName }
        )
    }

    fun defaults(ctx: Context): SupportDetails = buildDefaults()

    fun effective(ctx: Context): SupportDetails {
        val p = sp(ctx)
        if (!p.getBoolean(K_SAVED, false)) return buildDefaults()
        return SupportDetails(
            kofiUrl = SupportDetails.normalizeHttpsInput(p.getString(K_KOFI, "") ?: ""),
            paypalUrl = SupportDetails.normalizeHttpsInput(p.getString(K_PAYPAL, "") ?: ""),
            paypalEmail = (p.getString(K_PAYPAL_EMAIL, "") ?: "").trim(),
            ccpNumber = (p.getString(K_CCP, "") ?: "").trim(),
            ccpKey = (p.getString(K_CCP_KEY, "") ?: "").trim(),
            rip = (p.getString(K_RIP, "") ?: "").trim(),
            holderName = (p.getString(K_HOLDER, "") ?: "").trim()
        )
    }

    fun saveLocal(ctx: Context, d: SupportDetails) {
        sp(ctx).edit()
            .putBoolean(K_SAVED, true)
            .putString(K_KOFI, d.kofiUrl.trim())
            .putString(K_PAYPAL, d.paypalUrl.trim())
            .putString(K_PAYPAL_EMAIL, d.paypalEmail.trim())
            .putString(K_CCP, d.ccpNumber.trim())
            .putString(K_CCP_KEY, d.ccpKey.trim())
            .putString(K_RIP, d.rip.trim())
            .putString(K_HOLDER, d.holderName.trim())
            .apply()
    }

    fun resetToDefaults(ctx: Context) {
        sp(ctx).edit().putBoolean(K_SAVED, false).apply()
    }
}
