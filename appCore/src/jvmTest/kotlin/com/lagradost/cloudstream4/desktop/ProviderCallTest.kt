package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.data.jsonMapper
import com.lagradost.cloudstream4.desktop.ui.providerCall
import com.lagradost.cloudstream4.desktop.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An extension that times out has failed; only the caller being cancelled is a cancellation. */
class ProviderCallTest {
    @Test
    fun anExtensionsOwnTimeLimitIsAFailure() = runBlocking {
        val timedOut = providerCall { withTimeout(20) { delay(5_000) } }
        assertEquals("The site took too long to respond.", timedOut.exceptionOrNull()?.userMessage())
        assertTrue(providerCall { throw CancellationException("stopped") }.isFailure)
        assertTrue(providerCall { currentCoroutineContext().cancel() }.isFailure)
    }

    @Test
    fun aPageInPlaceOfDataIsNotShownAsItIs() = runBlocking {
        val answer = providerCall { jsonMapper.readTree("<html><h1>Not Found</h1></html>") }
        assertFalse("<" in answer.exceptionOrNull()!!.userMessage())
    }

    @Test
    fun aCancelledCallerStops() = runBlocking {
        var wentOn = false
        val job = launch { providerCall { delay(5_000) }; wentOn = true }
        delay(100)
        job.cancel()
        job.join()
        assertFalse(wentOn)
        // The caller's own time limit is the caller's too
        assertNull(withTimeoutOrNull(100) { providerCall { delay(5_000) } })
    }
}
