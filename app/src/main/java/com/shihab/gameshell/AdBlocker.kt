package com.shihab.gameshell

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * Hosts-file based ad blocker.
 *
 * `assets/hosts.txt` holds one domain per line (an optional `0.0.0.0 ` prefix and
 * `#` comments are tolerated). A request is blocked when its host equals an entry
 * or ends with `.entry`, so `ads.example.com` is caught by `example.com`.
 *
 * Keep the shipped list short: parsing happens once at startup and every blocked
 * domain costs a little memory on phones that don't have much of it.
 */
object AdBlocker {

    private var hosts: Set<String> = emptySet()

    /** Domains that must never be blocked, whatever the list says. */
    private val allow = setOf(
        "baperrasta.com",
        "www.baperrasta.com",
        "workers.dev",
        "cloudflare.com",
        "cloudflareinsights.com",
        "googleapis.com",
        "gstatic.com",
        "accounts.google.com",
    )

    fun load(context: Context) {
        hosts = try {
            context.assets.open("hosts.txt").bufferedReader().useLines { lines ->
                lines.mapNotNull { raw ->
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
                    val parts = line.split(Regex("\\s+"))
                    parts.lastOrNull()?.lowercase()?.takeIf { it.contains('.') }
                }.toHashSet()
            }
        } catch (e: Exception) {
            emptySet()
        }
    }

    fun shouldBlock(uri: Uri): Boolean {
        if (hosts.isEmpty()) return false
        val host = uri.host?.lowercase() ?: return false
        if (host in allow) return false
        var h = host
        while (true) {
            if (h in hosts && h !in allow) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
            if (!h.contains('.')) return false
        }
    }

    fun response(uri: Uri): WebResourceResponse? =
        if (shouldBlock(uri)) {
            WebResourceResponse(
                "text/plain",
                "utf-8",
                ByteArrayInputStream(ByteArray(0)),
            )
        } else {
            null
        }
}
