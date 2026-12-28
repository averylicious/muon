package dev.avery.muon

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class StorageInitializationTest {
    @Test fun simultaneousCallersOpenStorageOnceAndShareResult() = runTest {
        val main = StandardTestDispatcher(testScheduler, "main")
        val io = StandardTestDispatcher(testScheduler, "io")
        val scope = CoroutineScope(SupervisorJob() + main)
        var preparations = 0
        var bindings = 0
        val prepared = Any()
        val result = Any()
        val owner = StorageInitialization(scope, main, io, { preparations++; prepared }, { actual ->
            assertSame(prepared, actual)
            bindings++
            result
        })
        try {
            assertEquals(StorageAvailability.Opening, owner.availability.value)
            val a = async { owner.await() }
            val b = async { owner.await() }
            runCurrent()
            assertSame(result, a.await())
            assertSame(result, b.await())
            assertSame(result, owner.await())
            assertEquals(1, preparations)
            assertEquals(1, bindings)
            assertEquals(StorageAvailability.Ready, owner.availability.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun cancellingOneCallerDoesNotStopOtherWaitersOrStartASecondAttempt() = runTest {
        val main = StandardTestDispatcher(testScheduler)
        val executor = Executors.newSingleThreadExecutor()
        val io = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + main)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var prepared = 0
        var bound = 0
        var uiTurns = 0
        val result = Any()
        val owner = StorageInitialization(scope, main, io, {
            prepared++
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            Any()
        }, { bound++; result })
        try {
            val first = launch { owner.await() }
            val waiting = async { owner.await() }
            runCurrent()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(StorageAvailability.Opening, owner.availability.value)
            launch { uiTurns++ }
            runCurrent()
            assertEquals(1, uiTurns)
            first.cancelAndJoin()
            val joinedLater = async { owner.await() }
            runCurrent()
            assertEquals(1, prepared)
            assertEquals(0, bound)
            release.countDown()
            assertSame(result, waiting.await())
            assertSame(result, joinedLater.await())
            assertEquals(1, prepared)
            assertEquals(1, bound)
            assertEquals(StorageAvailability.Ready, owner.availability.value)
        } finally {
            release.countDown()
            scope.cancel()
            io.close()
        }
    }

    @Test fun preparationFailureStaysFailedNeverBindsOrRetriesAndReportsMessage() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var prepares = 0
        var binds = 0
        val failure = IOException("Injected preparation failure")
        val owner = StorageInitialization<Any, Any>(scope, dispatcher, dispatcher, { prepares++; throw failure }, { binds++; it })
        try {
            assertTrue(owner.unavailable().message!!.contains("still loading"))
            repeat(2) {
                try {
                    owner.await()
                    fail("Must fail")
                } catch (actual: IOException) {
                    assertEquals(failure.message, actual.message)
                }
            }
            assertEquals(1, prepares)
            assertEquals(0, binds)
            assertEquals(StorageAvailability.Failed, owner.availability.value)
            assertTrue(owner.unavailable().message!!.contains("files are safe"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun bindingFailureStaysFailedAndNeverRetries() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var prepares = 0
        var binds = 0
        val resource = Any()
        val failure = IOException("Injected binding failure")
        val owner = StorageInitialization<Any, Any>(scope, dispatcher, dispatcher, { prepares++; resource }, {
            assertSame(resource, it)
            binds++
            throw failure
        })
        try {
            repeat(2) {
                try {
                    owner.await()
                    fail("Must fail")
                } catch (actual: IOException) {
                    assertEquals(failure.message, actual.message)
                }
            }
            assertEquals(1, prepares)
            assertEquals(1, binds)
            assertEquals(StorageAvailability.Failed, owner.availability.value)
        } finally {
            scope.cancel()
        }
    }
}
