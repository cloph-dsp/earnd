package com.earnd.app.ui.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UiScopeTest {
    @Test fun guardedRunsOnErrorOnce() = runTest {
        val boom = IllegalStateException("boom")
        val logged = mutableListOf<Throwable>()
        var seen: Throwable? = null
        runGuarded({ throw boom }, { seen = it }, { logged.add(it) })
        assertSame(boom, seen)
        assertEquals(listOf(boom), logged)
    }

    @Test fun guardedRethrowsCancellation() = runTest {
        val logged = mutableListOf<Throwable>()
        var errored = false
        assertThrows(CancellationException::class.java) {
            runBlocking {
                runGuarded({ throw CancellationException("cancelled") }, { errored = true }, { logged.add(it) })
            }
        }
        assertFalse(errored)
        assertTrue(logged.isEmpty())
    }

    @Test fun guardedSuccessSkipsOnError() = runTest {
        val logged = mutableListOf<Throwable>()
        var ran = false
        var errored = false
        runGuarded({ ran = true }, { errored = true }, { logged.add(it) })
        assertTrue(ran)
        assertFalse(errored)
        assertTrue(logged.isEmpty())
    }

    @Test fun handlerIgnoresCancellation() {
        val logged = mutableListOf<Throwable>()
        val handler = uiExceptionHandler { logged.add(it) }
        val boom = IllegalStateException("boom")
        handler.handleException(EmptyCoroutineContext, boom)
        handler.handleException(EmptyCoroutineContext, CancellationException("cancelled"))
        assertEquals(listOf(boom), logged)
    }
}
