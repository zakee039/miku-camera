package com.example.mikucamera.ai

import java.util.concurrent.ExecutorService

/**
 * Per-profile FIFO concurrency dispatcher that enforces each API profile's
 * configured parallelism (1..5) and notifies callers once slots become idle.
 */
internal class AiConcurrencyDispatcher(private val executor: ExecutorService) {
    private data class QueuedTask(
        val taskId: String,
        val limitProvider: () -> Int,
        val action: () -> Unit,
        val onAfterRelease: (() -> Unit)?
    )

    private val lock = Any()
    private val runningByKey = HashMap<String, Int>()
    private val pendingByKey = HashMap<String, ArrayDeque<QueuedTask>>()
    private var totalRunning = 0
    private var totalPending = 0

    fun submit(
        key: String,
        taskId: String,
        limitProvider: () -> Int,
        action: () -> Unit,
        onAfterRelease: (() -> Unit)? = null
    ) {
        val toRun = ArrayList<QueuedTask>()
        synchronized(lock) {
            val queue = pendingByKey.getOrPut(key) { ArrayDeque() }
            queue.addLast(QueuedTask(taskId, limitProvider, action, onAfterRelease))
            totalPending++
            drainLocked(key, toRun)
        }
        dispatch(key, toRun)
    }

    private fun drainLocked(key: String, out: MutableList<QueuedTask>) {
        val queue = pendingByKey[key] ?: return
        while (queue.isNotEmpty()) {
            val next = queue.first()
            val limit = AiApiProfile.normalizeConcurrency(next.limitProvider())
            val running = runningByKey[key] ?: 0
            if (running >= limit) break
            queue.removeFirst()
            totalPending--
            runningByKey[key] = running + 1
            totalRunning++
            out.add(next)
        }
        if (queue.isEmpty()) {
            pendingByKey.remove(key)
        }
    }

    private fun dispatch(key: String, tasks: List<QueuedTask>) {
        for (task in tasks) {
            try {
                executor.execute {
                    try {
                        task.action()
                    } finally {
                        onTaskFinished(key, task.onAfterRelease)
                    }
                }
            } catch (error: Throwable) {
                onTaskFinished(key, task.onAfterRelease)
                throw error
            }
        }
    }

    private fun onTaskFinished(key: String, onAfterRelease: (() -> Unit)?) {
        val nextBatch = ArrayList<QueuedTask>()
        synchronized(lock) {
            val remaining = (runningByKey[key] ?: 0) - 1
            if (remaining <= 0) {
                runningByKey.remove(key)
            } else {
                runningByKey[key] = remaining
            }
            if (totalRunning > 0) {
                totalRunning--
            }
            drainLocked(key, nextBatch)
        }
        dispatch(key, nextBatch)
        onAfterRelease?.invoke()
    }

    fun cancelQueued(taskId: String): Int = synchronized(lock) {
        var removed = 0
        val iterator = pendingByKey.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val queue = entry.value
            val queueIterator = queue.iterator()
            while (queueIterator.hasNext()) {
                if (queueIterator.next().taskId == taskId) {
                    queueIterator.remove()
                    totalPending--
                    removed++
                }
            }
            if (queue.isEmpty()) {
                iterator.remove()
            }
        }
        removed
    }

    fun isIdle(): Boolean = synchronized(lock) {
        totalRunning == 0 && totalPending == 0
    }
}
