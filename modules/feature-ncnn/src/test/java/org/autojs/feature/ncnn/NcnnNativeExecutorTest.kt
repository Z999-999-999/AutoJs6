package org.autojs.feature.ncnn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Guards the second-init hang fix: every native NCNN call must run on
 * one long-lived owner thread (script threads die between runs, the
 * OpenMP pool must not be re-entered from a fresh thread), and a
 * timed-out native call must poison the executor so later calls fail
 * fast instead of queueing behind a spinning thread.
 */
class NcnnNativeExecutorTest {

    @Test
    fun callsRunOnOneStableOwnerThread() {
        val executor = NcnnNativeExecutor("test-ncnn-owner")
        val first = executor.call("load", 5_000) { Thread.currentThread() }
        val second = executor.call("load", 5_000) { Thread.currentThread() }
        assertEquals(first, second)
        assertEquals("test-ncnn-owner", first.name)
        assertTrue(first.isDaemon)
        assertNull(executor.stuck)
    }

    @Test
    fun reentrantCallFromOwnerThreadRunsInline() {
        val executor = NcnnNativeExecutor("test-ncnn-reentrant")
        val result = executor.call("outer", 5_000) {
            executor.call("inner", 5_000) { 42 }
        }
        assertEquals(42, result)
    }

    @Test
    fun timeoutPoisonsExecutorAndLaterCallsFailFast() {
        val executor = NcnnNativeExecutor("test-ncnn-stuck")
        val release = CountDownLatch(1)
        try {
            executor.call("load", 100) {
                // Simulate a native call spinning inside NCNN/OpenMP.
                release.await(10, TimeUnit.SECONDS)
                Unit
            }
            fail("expected NcnnNativeStuckException")
        } catch (e: NcnnNativeStuckException) {
            assertTrue(e.message!!.contains("timed out"))
            assertTrue(e.message!!.contains("Restart the app"))
        }
        assertNotNull(executor.stuck)
        val started = System.nanoTime()
        try {
            executor.call("load", 5_000) { Unit }
            fail("expected NcnnNativeStuckException after poisoning")
        } catch (e: NcnnNativeStuckException) {
            // Fail fast: must not queue behind the stuck call.
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("fail-fast took ${elapsedMs}ms", elapsedMs < 1_000)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun blockExceptionPropagatesUnwrapped() {
        val executor = NcnnNativeExecutor("test-ncnn-error")
        val seen = AtomicReference<Throwable?>()
        try {
            executor.call<Unit>("forward", 5_000) {
                throw IllegalStateException("boom")
            }
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            seen.set(e)
        }
        assertEquals("boom", seen.get()?.message)
        assertNull(executor.stuck)
    }

    @Test
    fun queuedCallFailsFastWhenRunningCallTimesOut() {
        val executor = NcnnNativeExecutor("test-ncnn-queued")
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val runningError = AtomicReference<Throwable?>()
        val running = Thread {
            try {
                executor.call("load", 200) {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    Unit
                }
            } catch (e: Throwable) {
                runningError.set(e)
            }
        }
        running.start()
        // Wait until the first call owns the thread, then queue behind it.
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val started = System.nanoTime()
        try {
            executor.call("load", 5_000) { Unit }
            fail("expected NcnnNativeStuckException for queued call")
        } catch (e: NcnnNativeStuckException) {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("queued fail-fast took ${elapsedMs}ms", elapsedMs < 3_000)
        } finally {
            release.countDown()
            running.join(5_000)
        }
        assertTrue(runningError.get() is NcnnNativeStuckException)
    }
}
