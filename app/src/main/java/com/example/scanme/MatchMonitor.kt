package com.example.scanme

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Local, opt-in camera measurements. The persisted report contains only aggregates. */
internal object MatchMonitor {
    const val DURATION_SECONDS = 300
    private const val PREFS = "match_monitor"
    private const val REPORT = "last_report"
    private const val MAX_SAMPLES = DURATION_SECONDS * 120

    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stop() }
    @Volatile private var active: Session? = null

    fun start(context: Context) {
        if (active != null) return
        val started = SystemClock.elapsedRealtime()
        active = Session(context.applicationContext, started)
        handler.postDelayed(timeout, DURATION_SECONDS * 1000L)
    }

    fun stop() {
        val session = active ?: return
        active = null
        handler.removeCallbacks(timeout)
        synchronized(session) {
            val elapsed = (SystemClock.elapsedRealtime() - session.started).coerceAtMost(DURATION_SECONDS * 1000L)
            session.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(REPORT, session.report(elapsed)).apply()
        }
    }

    fun secondsRemaining(): Int {
        val session = active ?: return 0
        val remaining = session.deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) {
            stop()
            return 0
        }
        return ((remaining + 999) / 1000).toInt()
    }

    fun lastReport(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(REPORT, null)

    fun beginFrame(cameraTimestamp: Long): Frame? {
        val session = active ?: return null
        if (SystemClock.elapsedRealtime() >= session.deadline) return null
        return Frame(session, cameraTimestamp)
    }

    class Frame internal constructor(private val session: Session, private val cameraTimestamp: Long) {
        private val startedNanos = System.nanoTime()
        private val startedMillis = SystemClock.elapsedRealtime()
        private var embeddingNanos = 0L
        private var matchingNanos = 0L
        private var detectionNanos = -1L
        private var faceCount = 0
        private var reusedCount = 0
        private var bestScore = 0f
        private var runnerUp = 0f
        private var hasBest = false
        private var hasSecond = false
        private val tracks = mutableMapOf<Int, Boolean>()

        fun detection(started: Long, faces: Int) {
            detectionNanos = System.nanoTime() - started
            faceCount = faces
        }

        fun embedding(started: Long) {
            embeddingNanos += System.nanoTime() - started
        }

        fun comparison(started: Long, best: Float, second: Float, hasBest: Boolean) {
            matchingNanos += System.nanoTime() - started
            if (hasBest && (!this.hasBest || best > bestScore)) {
                this.hasBest = true
                hasSecond = second.isFinite()
                bestScore = best
                runnerUp = second
            }
        }

        fun track(id: Int?, reused: Boolean, matched: Boolean) {
            if (reused) reusedCount++
            if (id != null) tracks[id] = matched
        }

        fun finish(generation: Int, completed: Boolean) {
            val ended = SystemClock.elapsedRealtime()
            synchronized(session) {
                if (active !== session || ended >= session.deadline) return
                session.frames++
                session.frameTimes.add(nanosToMs(System.nanoTime() - startedNanos))
                if (!completed) session.errors++
                if (detectionNanos >= 0) session.detectionTimes.add(nanosToMs(detectionNanos))
                if (embeddingNanos > 0) session.embeddingTimes.add(nanosToMs(embeddingNanos))
                if (matchingNanos > 0) session.matchTimes.add(nanosToMs(matchingNanos))
                session.faces += faceCount
                session.reused += reusedCount
                if (hasBest) session.best.add(bestScore)
                if (hasSecond) {
                    session.runnerUp.add(runnerUp)
                    session.gap.add(bestScore - runnerUp)
                }
                session.recordTracks(generation, tracks, startedMillis, ended)
                session.recordCameraTimestamp(generation, cameraTimestamp)
            }
        }
    }

    internal class Session(val context: Context, val started: Long) {
        val deadline = started + DURATION_SECONDS * 1000L
        var frames = 0
        var errors = 0
        var faces = 0
        var reused = 0
        val frameTimes = Samples()
        val detectionTimes = Samples()
        val embeddingTimes = Samples()
        val matchTimes = Samples()
        val best = Samples()
        val runnerUp = Samples()
        val gap = Samples()
        private val firstMatch = Samples()
        private val intervals = Samples()
        private var generation = Int.MIN_VALUE
        private var lastTimestamp = 0L
        private val seen = mutableMapOf<Int, Track>()
        private data class Track(val firstSeen: Long, var matched: Boolean = false)

        fun recordTracks(currentGeneration: Int, tracks: Map<Int, Boolean>, frameStarted: Long, now: Long) {
            if (generation != currentGeneration) {
                generation = currentGeneration
                seen.clear()
                lastTimestamp = 0L
            }
            seen.keys.retainAll(tracks.keys)
            for ((id, matched) in tracks) {
                val track = seen.getOrPut(id) { Track(frameStarted) }
                if (matched && !track.matched) {
                    track.matched = true
                    firstMatch.add((now - track.firstSeen).toFloat())
                }
            }
        }

        fun recordCameraTimestamp(currentGeneration: Int, timestamp: Long) {
            if (generation != currentGeneration || timestamp <= 0) return
            val interval = timestamp - lastTimestamp
            if (lastTimestamp > 0 && interval in 1..500_000_000L) {
                intervals.add(nanosToMs(interval))
            }
            lastTimestamp = timestamp
        }

        fun report(elapsed: Long): String = buildString {
            appendLine("Match monitor • ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Duration ${elapsed / 1000}s · Analyzed frames $frames · Errors $errors")
            appendLine("Face observations $faces · Reused track matches $reused")
            val cadence = intervals.percentile(0.5)
            if (intervals.size >= 10 && cadence != null && cadence > 0f) {
                appendLine("Estimated skipped frames ${intervals.estimatedSkips(cadence)} (based on gaps between analyzed frames)")
            } else {
                appendLine("Estimated skipped frames — insufficient camera timing")
            }
            appendLine()
            appendLine("Timing · median / 95th percentile")
            appendLine("Analysis ${frameTimes.timing()}")
            appendLine("Face detection ${detectionTimes.timing()}")
            appendLine("Embedding ${embeddingTimes.timing()}")
            appendLine("Reference matching ${matchTimes.timing()}")
            appendLine("First tracked match ${firstMatch.timing()}")
            appendLine()
            appendLine("Scores · median (${best.size} frames, ${runnerUp.size} with two candidates)")
            appendLine("Best ${best.medianScore()} · Runner-up ${runnerUp.medianScore()} · Gap ${gap.medianScore()}")
        }.trimEnd()
    }

    internal class Samples {
        private val values = FloatArray(MAX_SAMPLES)
        var size = 0
            private set

        fun add(value: Float) {
            if (size < values.size) values[size++] = value
        }

        fun percentile(fraction: Double): Float? {
            if (size == 0) return null
            val sorted = values.copyOf(size).apply { sort() }
            return sorted[(ceil(sorted.size * fraction).toInt() - 1).coerceAtLeast(0)]
        }

        fun timing() = percentile(0.5)?.let { median ->
            String.format(Locale.ROOT, "%.1f / %.1f ms (%d)", median, percentile(0.95), size)
        } ?: "—"

        fun medianScore() = percentile(0.5)?.let {
            String.format(Locale.ROOT, "%.3f", it)
        } ?: "—"

        fun estimatedSkips(cadence: Float): Int {
            var skipped = 0
            for (i in 0 until size) {
                if (values[i] >= cadence * 1.6f) skipped += (values[i] / cadence).roundToInt() - 1
            }
            return skipped
        }
    }

    private fun nanosToMs(nanos: Long) = nanos / 1_000_000f
}
