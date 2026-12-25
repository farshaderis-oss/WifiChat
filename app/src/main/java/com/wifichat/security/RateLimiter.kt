package com.wifichat.security

import java.util.concurrent.ConcurrentHashMap

/**
 * Sliding-window in-memory rate limiter for failed login attempts per IP address.
 */
class RateLimiter(
    private val maxFailures: Int = 5,
    private val windowMillis: Long = 60_000L
) {
    private val attempts = ConcurrentHashMap<String, MutableList<Long>>()

    fun isBlocked(key: String): Boolean {
        val now = System.currentTimeMillis()
        val list = attempts[key] ?: return false
        synchronized(list) {
            list.removeIf { now - it > windowMillis }
            return list.size >= maxFailures
        }
    }

    fun retryAfterSeconds(key: String): Long {
        val now = System.currentTimeMillis()
        val list = attempts[key] ?: return 0L
        synchronized(list) {
            list.removeIf { now - it > windowMillis }
            if (list.size < maxFailures) return 0L
            val oldest = list.minOrNull() ?: return 0L
            return ((windowMillis - (now - oldest)).coerceAtLeast(1000L) + 999L) / 1000L
        }
    }

    fun recordFailure(key: String) {
        val now = System.currentTimeMillis()
        val list = attempts.computeIfAbsent(key) { mutableListOf() }
        synchronized(list) {
            list.removeIf { now - it > windowMillis }
            list.add(now)
        }
    }

    fun recordSuccess(key: String) {
        attempts.remove(key)
    }
}
