package android.net

import kotlin.test.Test
import kotlin.test.assertEquals

class UriTest {
    @Test
    fun partsAndQuery() {
        val uri = Uri.parse("https://user@api.example.com:8443/a/b%20c?x=1&y=hello+w%C3%B6rld&x=2#frag")
        assertEquals("https", uri.getScheme())
        assertEquals("api.example.com", uri.getHost())
        assertEquals(8443, uri.getPort())
        assertEquals("/a/b c", uri.getPath())
        assertEquals(listOf("a", "b c"), uri.getPathSegments())
        assertEquals(setOf("x", "y"), uri.getQueryParameterNames())
        assertEquals("1", uri.getQueryParameter("x"))
        assertEquals("hello wörld", uri.getQueryParameter("y"))
        assertEquals("frag", uri.getFragment())
        assertEquals(emptySet<String>(), Uri.parse("https://example.com/p").getQueryParameterNames())
    }

    @Test
    fun builder() {
        val built = Uri.parse("https://example.com/p").buildUpon().appendPath("q r").appendQueryParameter("k", "a&b").build()
        assertEquals("https://example.com/p/q%20r?k=a%26b", built.toString())
        assertEquals("a&b", built.getQueryParameter("k"))
    }
}
