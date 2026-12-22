package com.mediahub.grabber.engine

import org.json.JSONObject

/**
 * Pure-JVM helpers for BotGuard WebView `wpc` PoToken rescue. No Android imports.
 * Kept separate from `WebViewPoTokenProvider` (which touches android.webkit / Looper) so JUnit runs them directly.
 */
object PoTokenScript {
    const val BRIDGE_NAME = "MGpotBridge"

    /**
     * Accepts a non-blank, single-line printable ASCII token of reasonable PoToken size (16..8192 chars).
     * Rejects CRLF/header-injection characters and whitespace.
     */
    fun isValidToken(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val s = raw.trim()
        if (s.length !in 16..8192) return false
        return s.all { c -> c.code in 33..126 }
    }

    /**
     * Optional rescue-only `?pot=` URL parameter for googlevideo direct URLs (GVS binding).
     * NEVER touches itag 18 (`18` is progressive muxed). Preserves existing query encoding (`sig`, `lsparams`, etc.).
     */
    fun withPot(url: String, pot: String?): String = YouTubeFastResolver.withPot(url, pot)

    /**
     * Builds JS evaluated on a real `https://www.youtube.com` page:
     *  - Dynamically scans `Object.getOwnPropertyNames(window)` for `window[k].bevasrs.wpc` (never hardcodes minified `k`).
     *  - Mints/reuses ONE minter promise (`wpc()` once, reused for subsequent bindings — never `shutdown()`/`destroy()`).
     *  - Calls `minter.mws({c: <contentBinding>, mc: false, me: false})`.
     *  - Retries `"SDF:notready"` (BotGuard warming up) every ~1000 ms (and retries `pollWpc` every 1000 ms if `wpc` not loaded yet),
     *    bounded by `deadlineMs`.
     *  - Delivers result back to `window.<bridgeName>.onToken(nonce, value)`.
     */
    fun buildMintJs(
        nonce: String,
        contentBinding: String,
        deadlineMs: Long,
        bridgeName: String = BRIDGE_NAME
    ): String {
        val nonceLit = JSONObject.quote(nonce)
        val bindingLit = JSONObject.quote(contentBinding)
        return """
            (function() {
                var nonce = $nonceLit;
                var bridge = window.$bridgeName;
                if (!bridge) return;
                var done = false;
                function finish(v) {
                    if (done) return;
                    done = true;
                    try { bridge.onToken(nonce, v || ""); } catch (e) {}
                }
                function findWpc() {
                    var keys = Object.getOwnPropertyNames(window);
                    for (var i = 0; i < keys.length; i++) {
                        try {
                            var v = window[keys[i]];
                            if (v && (typeof v === 'object' || typeof v === 'function') &&
                                v.bevasrs && typeof v.bevasrs.wpc === 'function') {
                                return v.bevasrs.wpc;
                            }
                        } catch (e) {}
                    }
                    return null;
                }
                var deadline = $deadlineMs;
                var binding = $bindingLit;
                var minterPromise = null;
                function pollWpc() {
                    if (done) return;
                    if (Date.now() >= deadline) { finish(""); return; }
                    var wpc = findWpc();
                    if (!wpc) { setTimeout(pollWpc, 1000); return; }
                    if (!minterPromise) {
                        try { minterPromise = Promise.resolve(wpc.call(window)); }
                        catch (e) {
                            minterPromise = null;
                            setTimeout(pollWpc, 1000);
                            return;
                        }
                    }
                    minterPromise.then(function(minter) {
                        function mintStep() {
                            if (done) return;
                            if (Date.now() >= deadline) { finish(""); return; }
                            if (!minter || typeof minter.mws !== 'function') { finish(""); return; }
                            var req;
                            try { req = minter.mws({c: binding, mc: false, me: false}); }
                            catch (syncErr) {
                                setTimeout(mintStep, 1000);
                                return;
                            }
                            Promise.resolve(req).then(function(tok) {
                                if (tok && typeof tok === 'string' && tok.length > 0) finish(tok);
                                else if (Date.now() < deadline) setTimeout(mintStep, 1000);
                                else finish("");
                            }, function(err) {
                                var msg = String(err && err.message ? err.message : err);
                                var isNotReady = msg.indexOf("SDF:notready") !== -1;
                                var waitMs = isNotReady ? 1000 : 1200;
                                setTimeout(mintStep, waitMs);
                            });
                        }
                        mintStep();
                    }, function() {
                        minterPromise = null;
                        if (Date.now() < deadline) setTimeout(pollWpc, 1000);
                        else finish("");
                    });
                }
                pollWpc();
            })();
        """.trimIndent()
    }
}
