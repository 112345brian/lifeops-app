package com.lifeops.briefing

import android.net.Uri
import android.util.Log
import java.io.IOException

/** Builds `$baseUrl$path?token=<url-encoded token>` -- shared by every
 * direct call to the panel API. WEB_TOKEN is free-text (editable through
 * the panel's own Settings page), so it can contain &, #, +, % and other
 * characters that would otherwise corrupt or truncate the query string;
 * OpenPanelAction.kt already encodes its token for exactly this reason,
 * this is the same fix for the direct-API call sites. `path` should
 * already have any of its own path-segment values (e.g. a task id)
 * encoded by the caller via [Uri.encode] -- this only encodes the token. */
internal fun authenticatedUrl(baseUrl: String, path: String, token: String): String {
    return "$baseUrl$path?token=${Uri.encode(token)}"
}

/** Posts a signal to the public ntfy topic lifeops's runner.py polls for
 * phone->server signals (see ntfy.py/runner.py's ingest()) -- the shared
 * plumbing behind every ntfy-relay use (task completion, token
 * registration, push-received acks), so the "topic not configured" guard
 * and the actual POST live in exactly one place instead of being
 * copy-pasted per signal type. */
internal fun postNtfySignal(body: String) {
    if (BuildConfig.NTFY_SIGNAL_TOPIC.isBlank()) {
        throw IOException("ntfy signal topic is not configured in local.properties")
    }
    httpRequest(
        url = "https://ntfy.sh/${BuildConfig.NTFY_SIGNAL_TOPIC}",
        method = "POST",
        body = body,
    )
}

/** Best-effort receipt confirmation for a persisted FCM push -- see
 * runner.py's _push_with_ack. Shared by BriefingPersistWorker and
 * NextTasksPersistWorker so the null-check/try-catch/log shape lives in
 * one place instead of being copy-pasted per worker. Never throws: a
 * failed ack just means the server retries the same content next tick
 * (the correct fallback), so it must not fail an otherwise-successful
 * persist. No-ops if [version] is null (an in-flight push sent before the
 * server started tagging messages with one). */
internal fun postPushAck(msgType: String, version: String?, tag: String) {
    version ?: return
    try {
        postNtfySignal("ack:$msgType:$version")
    } catch (e: IOException) {
        Log.w(tag, "failed to post ack for $msgType $version", e)
    }
}
