package dev.nikonsnap.transfer

import kotlin.math.ceil

/**
 * Rolling-window transfer speedometer. Measures throughput in bytes/sec across
 * a configurable time window (default 5 seconds).
 */
class Speedometer(
    private val windowMs: Long = 5_000L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class Sample(val tMs: Long, val cumulativeBytes: Long)

    private val lock = Any()
    private val samples = ArrayList<Sample>()
    private var totalBytes: Long = 0L

    fun reset() {
        synchronized(lock) {
            samples.clear()
            totalBytes = 0L
            samples.add(Sample(clockMs(), 0L))
        }
    }

    fun addBytes(delta: Long) {
        if (delta <= 0L) return
        synchronized(lock) {
            val now = clockMs()
            if (samples.isEmpty()) {
                samples.add(Sample(now, 0L))
            }
            totalBytes += delta
            samples.add(Sample(now, totalBytes))
            trimLocked(now)
        }
    }

    private fun trimLocked(now: Long) {
        val cutoff = now - windowMs
        var i = 0
        while (i < samples.size - 2 && samples[i + 1].tMs < cutoff) {
            i++
        }
        if (i > 0) {
            samples.subList(0, i).clear()
        }
    }

    /** Current rolling throughput in bytes/second, or 0.0 when insufficient data. */
    fun bytesPerSecond(): Double {
        synchronized(lock) {
            val now = clockMs()
            trimLocked(now)
            if (samples.size < 2) return 0.0
            val first = samples.first()
            val last = samples.last()
            val dtMs = last.tMs - first.tMs
            if (dtMs < MIN_WINDOW_DT_MS) return 0.0
            val dBytes = last.cumulativeBytes - first.cumulativeBytes
            if (dBytes <= 0L) return 0.0
            return dBytes * 1000.0 / dtMs.toDouble()
        }
    }

    companion object {
        private const val MIN_WINDOW_DT_MS = 200L

        fun estimateEtaSeconds(bytesPerSecond: Double, remainingBytes: Long): Long? {
            if (bytesPerSecond <= 1.0 || remainingBytes <= 0L) return null
            return ceil(remainingBytes / bytesPerSecond).toLong()
        }
    }
}
