package android.net

/**
 * Desktop stand-in for android.net.Uri. Without it extensions got a do-nothing placeholder whose
 * methods returned null: MovieBoxIN failed on getQueryParameterNames(). Like Android, parse() never
 * throws and keeps the text as given; parts are split on demand. Members not written here are
 * still patched in as do-nothing calls by AndroidStubs.
 */
class Uri private constructor(private val text: String) : Comparable<Uri> {

    private val scheme: String? = run {
        val colon = text.indexOf(':')
        if (colon <= 0) null
        else text.substring(0, colon).takeIf { s -> s.none { it == '/' || it == '?' || it == '#' } }
    }
    private val fragmentStart = text.indexOf('#')
    private val ssp: String = text.substring(scheme?.let { it.length + 1 } ?: 0, if (fragmentStart >= 0) fragmentStart else text.length)
    private val authority: String? = if (isHierarchical() && ssp.startsWith("//")) ssp.substring(2).substringBefore('/').substringBefore('?') else null
    private val path: String? = if (!isHierarchical()) null else
        ssp.removePrefix(authority?.let { "//$it" } ?: "").substringBefore('?')
    private val query: String? = if (isHierarchical() && '?' in ssp) ssp.substringAfter('?') else null

    fun getScheme(): String? = scheme
    fun isHierarchical(): Boolean = scheme == null || ssp.startsWith("/")
    fun isOpaque(): Boolean = !isHierarchical()
    fun isAbsolute(): Boolean = scheme != null
    fun isRelative(): Boolean = scheme == null
    fun getEncodedSchemeSpecificPart(): String = ssp
    fun getSchemeSpecificPart(): String = dec(ssp)
    fun getEncodedAuthority(): String? = authority
    fun getAuthority(): String? = authority?.let(::dec)
    fun getEncodedUserInfo(): String? = authority?.takeIf { '@' in it }?.substringBeforeLast('@')
    fun getUserInfo(): String? = getEncodedUserInfo()?.let(::dec)

    private val hostAndPort get() = authority?.substringAfterLast('@')
    fun getHost(): String? = hostAndPort?.let { hp ->
        if (hp.startsWith("[")) hp.substringBefore(']') + "]" else hp.substringBefore(':')
    }?.let(::dec)
    fun getPort(): Int {
        val hp = hostAndPort ?: return -1
        val tail = hp.substringAfter(']', hp)
        return if (':' in tail) tail.substringAfterLast(':').toIntOrNull() ?: -1 else -1
    }

    fun getEncodedPath(): String? = path
    fun getPath(): String? = path?.let(::dec)
    fun getEncodedQuery(): String? = query
    fun getQuery(): String? = query?.let(::dec)
    fun getEncodedFragment(): String? = if (fragmentStart >= 0) text.substring(fragmentStart + 1) else null
    fun getFragment(): String? = getEncodedFragment()?.let(::dec)
    fun getPathSegments(): List<String> = path.orEmpty().split('/').filter { it.isNotEmpty() }.map(::dec)
    fun getLastPathSegment(): String? = getPathSegments().lastOrNull()

    private fun queryPairs(): List<Pair<String, String>> {
        if (isOpaque()) throw UnsupportedOperationException("This isn't a hierarchical URI.")
        return query.orEmpty().split('&').filter { it.isNotEmpty() }
            .map { it.substringBefore('=') to it.substringAfter('=', "") }
    }

    fun getQueryParameterNames(): Set<String> = queryPairs().mapTo(LinkedHashSet()) { dec(it.first) }
    fun getQueryParameters(key: String): List<String> =
        queryPairs().filter { dec(it.first) == key }.map { dec(it.second.replace('+', ' ')) }
    fun getQueryParameter(key: String): String? = getQueryParameters(key).firstOrNull()
    fun getBooleanQueryParameter(key: String, defaultValue: Boolean): Boolean =
        getQueryParameter(key)?.lowercase()?.let { it != "false" && it != "0" } ?: defaultValue

    fun normalizeScheme(): Uri = scheme?.let { if (it == it.lowercase()) this else parse(it.lowercase() + text.substring(it.length)) } ?: this

    fun buildUpon(): Builder = Builder().also { b ->
        b.scheme(scheme)
        if (isOpaque()) b.opaque = ssp
        else { b.encodedAuthority(authority); b.encodedPath(path); b.encodedQuery(query) }
        b.encodedFragment(getEncodedFragment())
    }

    override fun toString(): String = text
    override fun equals(other: Any?): Boolean = other is Uri && other.text == text
    override fun hashCode(): Int = text.hashCode()
    override fun compareTo(other: Uri): Int = text.compareTo(other.text)

    class Builder {
        private var scheme: String? = null
        internal var opaque: String? = null
        private var authority: String? = null
        private var path: String? = null
        private var query: String? = null
        private var fragment: String? = null

        fun scheme(scheme: String?) = apply { this.scheme = scheme }
        fun opaquePart(opaquePart: String?) = apply { opaque = opaquePart?.let { encode(it, ":/?@") } }
        fun encodedOpaquePart(opaquePart: String?) = apply { opaque = opaquePart }
        fun authority(authority: String?) = apply { opaque = null; this.authority = authority?.let { encode(it, "@:[]") } }
        fun encodedAuthority(authority: String?) = apply { opaque = null; this.authority = authority }
        fun path(path: String?) = apply { opaque = null; this.path = path?.let { encode(it, "/") } }
        fun encodedPath(path: String?) = apply { opaque = null; this.path = path }
        fun appendPath(segment: String) = appendEncodedPath(encode(segment)!!)
        fun appendEncodedPath(segment: String) = apply {
            opaque = null
            path = path.orEmpty().removeSuffix("/") + "/" + segment.removePrefix("/")
        }
        fun query(query: String?) = apply { opaque = null; this.query = query?.let { encode(it, "=&") } }
        fun encodedQuery(query: String?) = apply { opaque = null; this.query = query }
        fun appendQueryParameter(key: String, value: String?) = apply {
            opaque = null
            val pair = encode(key) + "=" + encode(value.orEmpty())
            query = if (query.isNullOrEmpty()) pair else "$query&$pair"
        }
        fun clearQuery() = apply { query = null }
        fun fragment(fragment: String?) = apply { this.fragment = fragment?.let { encode(it) } }
        fun encodedFragment(fragment: String?) = apply { this.fragment = fragment }

        fun build(): Uri = parse(toString())

        override fun toString(): String = buildString {
            scheme?.let { append(it).append(':') }
            if (opaque != null) append(opaque)
            else {
                authority?.let { append("//").append(it) }
                path?.let { if (authority != null && it.isNotEmpty() && !it.startsWith("/")) append('/'); append(it) }
                query?.let { append('?').append(it) }
            }
            fragment?.let { append('#').append(it) }
        }
    }

    companion object {
        @JvmField
        val EMPTY: Uri = Uri("")

        @JvmStatic
        fun parse(uriString: String): Uri = Uri(uriString)

        @JvmStatic
        fun fromParts(scheme: String, ssp: String, fragment: String?): Uri =
            Builder().scheme(scheme).opaquePart(ssp).fragment(fragment).build()

        @JvmStatic
        fun withAppendedPath(baseUri: Uri, pathSegment: String): Uri = baseUri.buildUpon().appendEncodedPath(pathSegment).build()

        @JvmStatic
        fun encode(s: String?): String? = encode(s, null)

        /** Like Android: keeps letters, digits, "_-!.~'()*" and [allow]; everything else becomes %XX of its UTF-8 bytes. */
        @JvmStatic
        fun encode(s: String?, allow: String?): String? {
            if (s == null) return null
            val keep = "_-!.~'()*" + allow.orEmpty()
            return buildString {
                for (ch in s) {
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch in keep) append(ch)
                    else ch.toString().toByteArray(Charsets.UTF_8).forEach { append('%').append("%02X".format(it.toInt() and 0xFF)) }
                }
            }
        }

        /** Like Android: %XX sequences become UTF-8 text, '+' is kept, malformed escapes are left as they are. */
        @JvmStatic
        fun decode(s: String?): String? {
            if (s == null || '%' !in s) return s
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val hex = if (s[i] == '%' && i + 2 <= s.lastIndex) s.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (hex != null) { out.write(hex); i += 3 }
                else { out.write(s[i].toString().toByteArray(Charsets.UTF_8)); i++ }
            }
            return out.toString(Charsets.UTF_8)
        }

        private fun dec(s: String): String = decode(s)!!
    }
}
