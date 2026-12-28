package com.ankit.whatsyap

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReleaseCheckTest {
    private val saved = RuntimeEnvironment.getApplication().getSharedPreferences("release_check_test", Context.MODE_PRIVATE)
    private val day = 24 * 60 * 60 * 1000L
    private var now = 1_800_000_000_000L
    private var online = true
    private var asked = 0
    private val crashes = mutableListOf<Throwable>()

    // A new one each time stands for the app starting again: only what was saved carries over.
    private fun started(installed: String = "1.0.0", latest: suspend () -> String? = { "1.0.1" }) = ReleaseCheck(
        CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> crashes += error }), installed, saved, { now }, { online }, { asked++; latest() })

    @Test fun asksOnceADayHoweverOftenTheAppIsOpened() {
        val check = started()
        repeat(5) { check.check() }
        started().check()
        now += day - 1
        started().check()
        assertEquals(1, asked)
        now += 1
        check.check()
        assertEquals(2, asked)
    }

    @Test fun offersANewerReleaseUntilAnsweredAndAgainTheNextDay() {
        val check = started()
        check.check()
        assertEquals("1.0.1", check.newer.value)
        check.answered()
        check.check()
        assertNull(check.newer.value)
        now += day
        check.check()
        assertEquals("1.0.1", check.newer.value)
    }

    @Test fun staysQuietWhenUpToDateOrUnclear() {
        for (answer in listOf("1.0.0", "0.9.9", null)) {
            val check = started { answer }
            check.check()
            assertNull(check.newer.value)
            now += day
        }
        assertEquals(3, asked)
    }

    @Test fun aFailureIsQuietAndCountsForTheDay() {
        val check = started { throw IOException("HTTP 503") }
        check.check()
        check.check()
        assertNull(check.newer.value)
        assertEquals(1, asked)
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test fun openingOfflineDoesNotUseUpTheDay() {
        online = false
        val check = started()
        check.check()
        assertEquals(0, asked)
        online = true
        check.check()
        assertEquals(1, asked)
    }

    @Test fun aClockSetBackDoesNotStopTheCheck() {
        started().check()
        now -= 30 * day
        started().check()
        assertEquals(2, asked)
    }

    @Test fun onlyFullReleasesCount() {
        val page = "https://github.com/creativeidiot123/whatsyap/releases"
        assertEquals("1.2.10", releaseVersion("$page/tag/v1.2.10"))
        assertEquals("1.1", releaseVersion("$page/tag/v1.1"))
        for (other in listOf(page, "$page/latest", "$page/tag/v1.2.0-pre.1", "$page/tag/nightly",
            "https://example.org/a/b/releases/tag/v9.0.0")) assertNull(other, releaseVersion(other))
    }

    @Test fun versionsCompareAsNumbers() {
        assertTrue(isNewerRelease("1.0.10", "1.0.9"))
        assertTrue(isNewerRelease("2.0.0", "1.9.9"))
        assertTrue(isNewerRelease("1.2.0", "1.2.0-pre.1"))
        assertTrue(isNewerRelease("1.1", "1.0.9"))
        assertTrue(isNewerRelease("1.1.1", "1.1"))
        assertFalse(isNewerRelease("1.1", "1.1.0"))
        assertFalse(isNewerRelease("1.2.0", "1.2.0"))
        assertFalse(isNewerRelease("1.9.9", "2.0.0"))
        assertFalse(isNewerRelease("1.2.0", "1.3.0-pre.1"))
        assertFalse(isNewerRelease("1.2.0", "unknown"))
        assertFalse(isNewerRelease("99999999999.0.0", "1.0.0"))
    }
}
