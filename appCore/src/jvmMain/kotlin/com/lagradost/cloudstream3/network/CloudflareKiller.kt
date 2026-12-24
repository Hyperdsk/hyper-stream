package com.lagradost.cloudstream3.network

import com.lagradost.cloudstream3.USER_AGENT
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Interceptor
import okhttp3.Response
import java.net.URI

/**
 * The CloudStream Android app's Cloudflare solver, which extensions add to their requests, with the
 * same name and signatures. Passing a Cloudflare check takes a web view, which computers don't have
 * here, so requests go through as they are: sites without a check work, and one that asks for it
 * answers with its error page. Without this class the extension got a placeholder that isn't an
 * [Interceptor], and failed even on sites that never check.
 */
class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"

        fun parseCookieMap(cookie: String): Map<String, String> =
            cookie.split(";").associate {
                val split = it.split("=")
                (split.getOrNull(0)?.trim() ?: "") to (split.getOrNull(1)?.trim() ?: "")
            }.filter { it.key.isNotBlank() && it.value.isNotBlank() }
    }

    val savedCookies: MutableMap<String, Map<String, String>> = mutableMapOf()

    /** The default user agent, and any cookies saved for the site, for links handed to a player. */
    fun getCookieHeaders(url: String): Headers {
        val cookies = savedCookies[URI(url).host].orEmpty()
        val cookie = if (cookies.isEmpty()) emptyMap() else mapOf("Cookie" to cookies.entries.joinToString(" ") { "${it.key}=${it.value};" })
        return (mapOf("user-agent" to USER_AGENT) + cookie).toHeaders()
    }

    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}
