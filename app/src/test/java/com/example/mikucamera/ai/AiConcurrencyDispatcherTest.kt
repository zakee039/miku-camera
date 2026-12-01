package com.example.mikucamera.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AiConcurrencyDispatcherTest {

    @Test
    fun normalizeConcurrencyClampsRangeAndKeepsDefault() {
        assertEquals(3, AiApiProfile.DEFAULT_CONCURRENCY)
        assertEquals(1, AiApiProfile.normalizeConcurrency(-10))
        assertEquals(1, AiApiProfile.normalizeConcurrency(0))
        for (limit in 1..5) {
            assertEquals(limit, AiApiProfile.normalizeConcurrency(limit))
        }
        assertEquals(5, AiApiProfile.normalizeConcurrency(6))
        assertEquals(5, AiApiProfile.normalizeConcurrency(99))
    }

    @Test
    fun enforcesAndReachesConfiguredConcurrencyLimits() {
        for (limit in listOf(1, 2, 3, 5)) {
            val executor = Executors.newCachedThreadPool()
            try {
                val dispatcher = AiConcurrencyDispatcher(executor)
                val active = AtomicInteger(0)
                val peak = AtomicInteger(0)
                val firstBatchStarted = CountDownLatch(limit)
                val releaseFirstBatch = CountDownLatch(1)
                val allFinished = CountDownLatch(5)
                val afterReleaseCount = AtomicInteger(0)

                repeat(5) { index ->
                    dispatcher.submit(
                        key = "profile-$limit",
                        taskId = "task-$index",
                        limitProvider = { limit },
                        action = {
                            val current = active.incrementAndGet()
                            peak.accumulateAndGet(current, ::maxOf)
                            if (index < limit) {
                                firstBatchStarted.countDown()
                                assertTrue(releaseFirstBatch.await(5, TimeUnit.SECONDS))
                            }
                            active.decrementAndGet()
                        },
                        onAfterRelease = {
                            afterReleaseCount.incrementAndGet()
                            allFinished.countDown()
                        }
                    )
                }

                assertTrue("Expected $limit tasks to start concurrently", firstBatchStarted.await(5, TimeUnit.SECONDS))
                Thread.sleep(40)
                assertEquals(limit, active.get())
                assertFalse(dispatcher.isIdle())

                releaseFirstBatch.countDown()
                assertTrue(allFinished.await(5, TimeUnit.SECONDS))
                assertEquals(limit, peak.get())
                assertEquals(5, afterReleaseCount.get())
                assertTrue(dispatcher.isIdle())
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun separateProfileKeysRunIndependently() {
        val executor = Executors.newCachedThreadPool()
        try {
            val dispatcher = AiConcurrencyDispatcher(executor)
            val keyAActive = AtomicInteger(0)
            val keyBActive = AtomicInteger(0)
            val keyAPeak = AtomicInteger(0)
            val keyBPeak = AtomicInteger(0)
            val started = CountDownLatch(4) // 1 from keyA + 3 from keyB
            val release = CountDownLatch(1)
            val done = CountDownLatch(6)

            repeat(3) { i ->
                dispatcher.submit(
                    key = "key-a",
                    taskId = "a-$i",
                    limitProvider = { 1 },
                    action = {
                        val cur = keyAActive.incrementAndGet()
                        keyAPeak.accumulateAndGet(cur, ::maxOf)
                        if (i == 0) started.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                        keyAActive.decrementAndGet()
                    },
                    onAfterRelease = { done.countDown() }
                )
            }
            repeat(3) { i ->
                dispatcher.submit(
                    key = "key-b",
                    taskId = "b-$i",
                    limitProvider = { 3 },
                    action = {
                        val cur = keyBActive.incrementAndGet()
                        keyBPeak.accumulateAndGet(cur, ::maxOf)
                        started.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                        keyBActive.decrementAndGet()
                    },
                    onAfterRelease = { done.countDown() }
                )
            }

            assertTrue(started.await(5, TimeUnit.SECONDS))
            Thread.sleep(40)
            assertEquals(1, keyAActive.get())
            assertEquals(3, keyBActive.get())

            release.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(1, keyAPeak.get())
            assertEquals(3, keyBPeak.get())
            assertTrue(dispatcher.isIdle())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun dynamicLimitIncreaseDrainsQueuedTasksUpToNewLimit() {
        val executor = Executors.newCachedThreadPool()
        try {
            val dispatcher = AiConcurrencyDispatcher(executor)
            val limit = AtomicInteger(1)
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val nextThreeStarted = CountDownLatch(3)
            val releaseNextThree = CountDownLatch(1)
            val allDone = CountDownLatch(4)
            val active = AtomicInteger(0)
            val peak = AtomicInteger(0)

            dispatcher.submit(
                key = "dynamic",
                taskId = "t0",
                limitProvider = { limit.get() },
                action = {
                    val cur = active.incrementAndGet()
                    peak.accumulateAndGet(cur, ::maxOf)
                    firstStarted.countDown()
                    assertTrue(releaseFirst.await(5, TimeUnit.SECONDS))
                    active.decrementAndGet()
                },
                onAfterRelease = { allDone.countDown() }
            )

            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

            for (i in 1..3) {
                dispatcher.submit(
                    key = "dynamic",
                    taskId = "t$i",
                    limitProvider = { limit.get() },
                    action = {
                        val cur = active.incrementAndGet()
                        peak.accumulateAndGet(cur, ::maxOf)
                        nextThreeStarted.countDown()
                        assertTrue(releaseNextThree.await(5, TimeUnit.SECONDS))
                        active.decrementAndGet()
                    },
                    onAfterRelease = { allDone.countDown() }
                )
            }

            Thread.sleep(40)
            assertEquals(1, active.get())

            limit.set(3)
            releaseFirst.countDown()

            assertTrue(nextThreeStarted.await(5, TimeUnit.SECONDS))
            Thread.sleep(40)
            assertEquals(3, active.get())

            releaseNextThree.countDown()
            assertTrue(allDone.await(5, TimeUnit.SECONDS))
            assertEquals(3, peak.get())
            assertTrue(dispatcher.isIdle())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun cancelQueuedRemovesPendingTaskAndAllowsIdleAfterRunningCompletes() {
        val executor = Executors.newCachedThreadPool()
        try {
            val dispatcher = AiConcurrencyDispatcher(executor)
            val executed = Collections.synchronizedList(mutableListOf<String>())
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val allDone = CountDownLatch(2)

            dispatcher.submit(
                key = "cancel-key",
                taskId = "t1",
                limitProvider = { 1 },
                action = {
                    executed.add("t1")
                    firstStarted.countDown()
                    assertTrue(releaseFirst.await(5, TimeUnit.SECONDS))
                },
                onAfterRelease = { allDone.countDown() }
            )
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

            dispatcher.submit(
                key = "cancel-key",
                taskId = "t2",
                limitProvider = { 1 },
                action = { executed.add("t2") },
                onAfterRelease = { allDone.countDown() }
            )
            dispatcher.submit(
                key = "cancel-key",
                taskId = "t3",
                limitProvider = { 1 },
                action = { executed.add("t3") },
                onAfterRelease = { allDone.countDown() }
            )

            assertEquals(1, dispatcher.cancelQueued("t2"))
            assertEquals(0, dispatcher.cancelQueued("t2"))
            assertFalse(dispatcher.isIdle())

            releaseFirst.countDown()
            assertTrue(allDone.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("t1", "t3"), executed)
            assertTrue(dispatcher.isIdle())
        } finally {
            executor.shutdownNow()
        }
    }
}
