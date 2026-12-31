package com.lagradost.cloudstream4.desktop.ui

import com.fasterxml.jackson.core.JsonProcessingException
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.MainAPI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

// Under the list's lock: extensions add providers on another thread while screens look them up
fun providerByName(name: String): MainAPI? = APIHolder.allProviders.withLock { APIHolder.allProviders.firstOrNull { it.name == name } }

/**
 * Runs extension code off the UI thread and turns any failure, including Errors, into a Result.
 *
 * An extension's own time limit running out throws a CancellationException too. Only the caller
 * being cancelled ends the caller: anything else is the extension failing, like any other error.
 */
suspend fun <T> providerCall(block: suspend () -> T): Result<T> {
    val caller = currentCoroutineContext()
    return try {
        withContext(Dispatchers.IO) {
            try {
                Result.success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    } catch (e: CancellationException) {
        caller.ensureActive()
        Result.failure(e)
    }
}

/**
 * True when no well-known site can be looked up: the device has no internet, rather than one
 * site being down. Two hosts, so one of them being down isn't taken for no connection.
 */
suspend fun isOffline(): Boolean = withContext(Dispatchers.IO) {
    listOf("www.google.com", "one.one.one.one").none { host -> runCatching { java.net.InetAddress.getByName(host) }.isSuccess }
}

fun Throwable.userMessage(): String = when (this) {
    is NotImplementedError -> "This provider doesn't support that."
    is ErrorLoadingException -> message ?: "The provider could not load this."
    is UnknownHostException -> "Couldn't reach ${message ?: "the site"}. Check your connection."
    is SocketTimeoutException, is TimeoutCancellationException -> "The site took too long to respond."
    is CancellationException -> "The extension stopped before it was done."
    // Its own message is the whole page the site sent
    is JsonProcessingException -> "The site sent an answer this extension can't read. It may be down or have moved, and the extension may need an update."
    is SSLException -> "Secure connection failed: ${message ?: ""}"
    is NoClassDefFoundError, is NoSuchMethodError -> "This extension uses Android-only code: ${message?.replace('/', '.')}"
    else -> message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}
