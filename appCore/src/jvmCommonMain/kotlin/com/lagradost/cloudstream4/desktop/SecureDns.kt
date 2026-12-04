package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.UnsafeSSL
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.insecureApp
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress

/**
 * DNS over HTTPS: looks site names up through an encrypted resolver instead of the network's own,
 * for extensions whose sites the internet provider blocks by DNS. Same choices as the CloudStream
 * Android app. It is set on the HTTP client the app and every extension share (`app`).
 */
object SecureDns {
    class Resolver(val name: String, val url: String, val bootstrap: List<String>)

    val resolvers = listOf(
        Resolver("Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")),
        Resolver("Google", "https://dns.google/dns-query", listOf("8.8.8.8", "8.8.4.4")),
        Resolver("AdGuard", "https://dns-unfiltered.adguard.com/dns-query", listOf("94.140.14.140", "94.140.14.141")),
        Resolver("Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
        Resolver("Canadian Shield", "https://private.canadianshield.cira.ca/dns-query", listOf("149.112.121.10", "149.112.122.10")),
    )

    fun resolver(name: String?): Resolver? = resolvers.firstOrNull { it.name == name }

    /** The clients as they were before any resolver was set, so switching resolvers doesn't stack them. */
    private var plain: OkHttpClient? = null
    private var plainInsecure: OkHttpClient? = null

    /** Applies the saved choice now, and again whenever it changes. Call once, before extensions load. */
    fun start(scope: CoroutineScope) {
        apply(SettingsStore.state.value.dnsOverHttps)
        scope.launch {
            SettingsStore.state.map { it.dnsOverHttps }.distinctUntilChanged().collect { apply(it) }
        }
    }

    @OptIn(UnsafeSSL::class)
    @Synchronized
    private fun apply(name: String?) {
        val base = plain ?: app.baseClient.also { plain = it }
        val baseInsecure = plainInsecure ?: insecureApp.baseClient.also { plainInsecure = it }
        val resolver = resolver(name)
        app.baseClient = if (resolver == null) base else base.newBuilder().dns(dns(resolver, base)).build()
        insecureApp.baseClient = if (resolver == null) baseInsecure else baseInsecure.newBuilder().dns(dns(resolver, base)).build()
    }

    private fun dns(resolver: Resolver, client: OkHttpClient): DnsOverHttps =
        DnsOverHttps.Builder()
            .client(client)
            .url(resolver.url.toHttpUrl())
            // The resolver's own address, so finding it doesn't need the network's DNS
            .bootstrapDnsHosts(resolver.bootstrap.map { InetAddress.getByName(it) })
            .build()
}
