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

    @Test fun onErrorThrowIsLoggedOnceAndNotPropagated() = runTest {
        val boom = IllegalStateException("boom")
        val onErrorBoom = IllegalStateException("onError boom")
        val logged = mutableListOf<Throwable>()
        runGuarded({ throw boom }, { throw onErrorBoom }, { logged.add(it) })
        assertEquals(listOf(boom, onErrorBoom), logged)
    }

    @Test fun handlerRethrowsWhenDebug() {
        val boom = IllegalStateException("boom")
        val loggedDebug = mutableListOf<Throwable>()
        val debugHandler = uiExceptionHandler(log = { loggedDebug.add(it) }, rethrowDebug = { true })
        assertSame(boom, assertThrows(IllegalStateException::class.java) {
            debugHandler.handleException(EmptyCoroutineContext, boom)
        })
        assertEquals(listOf(boom), loggedDebug)

        val loggedRelease = mutableListOf<Throwable>()
        val releaseHandler = uiExceptionHandler(log = { loggedRelease.add(it) }, rethrowDebug = { false })
        releaseHandler.handleException(EmptyCoroutineContext, boom)
        assertEquals(listOf(boom), loggedRelease)
    }

    @Test fun throwingLoggerDoesNotEscapeRunGuarded() = runTest {
        val boom = IllegalStateException("boom")
        var seen: Throwable? = null
        runGuarded({ throw boom }, { seen = it }, { throw IllegalStateException("logger boom") })
        assertSame(boom, seen)
    }

    @Test fun throwingLoggerStillRethrowsOriginalInDebugHandler() {
        val boom = IllegalStateException("boom")
        val handler = uiExceptionHandler(log = { throw IllegalStateException("logger boom") }, rethrowDebug = { true })
        assertSame(boom, assertThrows(IllegalStateException::class.java) {
            handler.handleException(EmptyCoroutineContext, boom)
        })
    }

    @Test fun handlerIgnoresCancellation() {
        val logged = mutableListOf<Throwable>()
        val handler = uiExceptionHandler(log = { logged.add(it) }, rethrowDebug = { false })
        val boom = IllegalStateException("boom")
        handler.handleException(EmptyCoroutineContext, boom)
        handler.handleException(EmptyCoroutineContext, CancellationException("cancelled"))
        assertEquals(listOf(boom), logged)
    }
}
