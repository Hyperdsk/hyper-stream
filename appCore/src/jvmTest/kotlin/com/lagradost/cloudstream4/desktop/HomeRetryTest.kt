package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream4.desktop.data.SettingsStore
import com.lagradost.cloudstream4.desktop.ui.HomeModel
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeRetryTest {
    /** Fails, then gives nothing, then works, as a site does while its session is being set up. */
    private class Flaky : MainAPI() {
        override var name = "FlakyHome"
        override var mainUrl = "https://flaky.test"
        override val hasMainPage = true
        override val mainPage = mainPageOf("a" to "Films")
        var calls = 0

        init { sourcePlugin = "test-home-retry" }

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? = when (++calls) {
            1 -> throw IOException("not ready")
            2 -> null
            else -> newHomePageResponse(request, listOf(newMovieSearchResponse("Film", "$mainUrl/1", TvType.Movie)), hasNext = false)
        }
    }

    @Test
    fun homeTriesAgainWhenNothingCameBack() = runBlocking {
        val api = Flaky()
        APIHolder.allProviders.withLock { APIHolder.allProviders.add(api) }
        // Opens on this provider, as after choosing it in an earlier run
        val before = SettingsStore.state.value.homeProvider
        SettingsStore.update { it.copy(homeProvider = api.name) }
        val model = HomeModel()
        try {
            val done = withTimeout(20_000) { model.state.first { it.provider == api.name && !it.loading && (it.rows.isNotEmpty() || it.error != null) } }
            assertEquals(null, done.error)
            assertEquals(listOf("Films"), done.rows.map { it.name })
            assertEquals(3, api.calls)
        } finally {
            model.dispose()
            SettingsStore.update { it.copy(homeProvider = before) }
            APIHolder.allProviders.withLock { APIHolder.allProviders.remove(api) }
        }
    }

    /** Takes a moment to answer, like most sites. */
    private class Slow : MainAPI() {
        override var name = "SlowHome"
        override var mainUrl = "https://slow.test"
        override val hasMainPage = true
        override val mainPage = mainPageOf("a" to "Films")
        val calls = AtomicInteger()

        init { sourcePlugin = "test-home-slow" }

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
            calls.incrementAndGet()
            delay(1_500)
            return newHomePageResponse(request, listOf(newMovieSearchResponse("Film", "$mainUrl/1", TvType.Movie)), hasNext = false)
        }
    }

    @Test
    fun onlyItsOwnExtensionUpdatingStartsALoadingHomeOver() = runBlocking {
        val old = Slow()
        val new = Slow()
        APIHolder.allProviders.withLock { APIHolder.allProviders.add(old) }
        val before = SettingsStore.state.value.homeProvider
        SettingsStore.update { it.copy(homeProvider = old.name) }
        val model = HomeModel()
        try {
            withTimeout(5_000) { while (old.calls.get() == 0) delay(20) }
            repeat(3) {
                ExtensionManager.providersChanged()
                delay(150)
            }
            assertEquals(1, old.calls.get(), "other extensions updating left it loading")

            APIHolder.allProviders.withLock {
                APIHolder.allProviders.remove(old)
                APIHolder.allProviders.add(new)
            }
            ExtensionManager.providersChanged()
            withTimeout(10_000) { model.state.first { it.rows.isNotEmpty() } }
            assertEquals(1, old.calls.get())
            assertEquals(1, new.calls.get(), "its own update loaded it again")
        } finally {
            model.dispose()
            SettingsStore.update { it.copy(homeProvider = before) }
            APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll(listOf(old, new)) }
        }
    }

    @Test
    fun theChosenExtensionLoadingLastIsStillTheOneShown() = runBlocking {
        val first = Slow()
        val chosen = Slow().apply { name = "ChosenHome"; sourcePlugin = "test-home-chosen" }
        APIHolder.allProviders.withLock { APIHolder.allProviders.add(first) }
        val before = SettingsStore.state.value.homeProvider
        SettingsStore.update { it.copy(homeProvider = chosen.name) }
        val model = HomeModel()
        try {
            // Starting up: extensions load one after another, and Home shows one that's ready
            withTimeout(5_000) { model.state.first { it.provider != null } }
            APIHolder.allProviders.withLock { APIHolder.allProviders.add(chosen) }
            ExtensionManager.providersChanged()
            withTimeout(5_000) { model.state.first { it.provider == chosen.name && it.rows.isNotEmpty() } }
            assertEquals(1, chosen.calls.get())
        } finally {
            model.dispose()
            SettingsStore.update { it.copy(homeProvider = before) }
            APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll(listOf(first, chosen)) }
        }
    }
}
