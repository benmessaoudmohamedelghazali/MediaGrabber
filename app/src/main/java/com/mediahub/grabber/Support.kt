package com.mediahub.grabber

/**
 * Open-source Support & Donation configuration.
 *
 * Values are populated from `BuildConfig` (configured via an optional gitignored
 * `support.properties` file at build time). In public source builds, all
 * personal payment/account identifiers default to empty strings so nothing
 * private is committed to version control.
 */
object Support {

    val KOFI_URL: String get() = BuildConfig.SUPPORT_URL
    val PROVIDER: String get() = BuildConfig.SUPPORT_PROVIDER.ifBlank { "Ko-fi" }
    val PAYPAL_URL: String get() = BuildConfig.SUPPORT_PAYPAL_URL

    val CCP_NUMBER: String get() = BuildConfig.SUPPORT_CCP_NUMBER
    val CCP_KEY: String get() = BuildConfig.SUPPORT_CCP_KEY
    val RIP: String get() = BuildConfig.SUPPORT_RIP
    val REDOTPAY_ID: String get() = BuildConfig.SUPPORT_REDOTPAY_ID
    const val ACCOUNT_HOLDER = ""

    const val BLURB =
        "Media Grabber is 100% open-source, ad-free, and has zero tracking. " +
            "Contributions and stars on GitHub help keep the engine updated."

    const val TRANSFER_HINT =
        "Algeria · CCP / Baridimob. Copy the RIP and paste it in your bank app, or use the CCP number with its clé."

    val ccpPretty: String
        get() = if (CCP_NUMBER.isNotBlank() && CCP_KEY.isNotBlank()) "$CCP_NUMBER clé $CCP_KEY" else ""

    val ripPretty: String
        get() = if (RIP.length == 20)
            "${RIP.substring(0, 3)} ${RIP.substring(3, 8)} ${RIP.substring(8, 18)} ${RIP.substring(18)}"
        else RIP

    val hasKoFi: Boolean get() = KOFI_URL.startsWith("https://") && !KOFI_URL.contains("REPLACE_ME")
    val hasRedot: Boolean get() = REDOTPAY_ID.isNotBlank()
    val hasTransfer: Boolean get() = CCP_NUMBER.isNotBlank() && RIP.isNotBlank()
}
