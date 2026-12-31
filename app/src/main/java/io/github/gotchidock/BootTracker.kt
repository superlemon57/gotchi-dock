package io.github.gotchidock

import io.github.gotchidock.link.BootPhase
import io.github.gotchidock.link.BootProgress

enum class BootStage { PI, LINK, NETWORK, SERVICES, READY }

enum class BootEnd { READY, FAILED, TIMEOUT, CANCELLED }

/** A start being followed. Times are milliseconds of `elapsedRealtime`. */
data class Boot(
    val began: Long,
    /** False when the Pi was already powered: the duration then says nothing about a full start. */
    val complete: Boolean,
    val typicalSeconds: Long?,
    val reached: Map<BootStage, Long> = emptyMap(),
    val progress: BootProgress? = null,
    val end: BootEnd? = null,
) {
    /** The step in progress. */
    val stage: BootStage
        get() = BootStage.entries.first { it !in reached || it == BootStage.READY }

    val active get() = end == null || end == BootEnd.FAILED

    fun seconds(now: Long) = (now - began) / 1000

    fun isLate(now: Long) = end == null && seconds(now) > maxOf(LATE_AFTER, (typicalSeconds ?: 0) * 3 / 2)

    /** Seconds spent in a finished stage. */
    fun duration(stage: BootStage): Long? {
        val finished = reached[stage] ?: return null
        val before = BootStage.entries.take(stage.ordinal).mapNotNull { reached[it] }.maxOrNull() ?: began
        return (finished - before) / 1000
    }

    fun reach(stage: BootStage, now: Long): Boot {
        if (end != null && end != BootEnd.FAILED) return this
        val more = BootStage.entries.take(stage.ordinal + 1).filter { it !in reached }.associateWith { now }
        val next = if (more.isEmpty()) this else copy(reached = reached + more)
        return if (stage == BootStage.READY) next.copy(end = BootEnd.READY) else next
    }

    fun progress(value: BootProgress, now: Long): Boot {
        if (end != null && end != BootEnd.FAILED) return this
        val next = reach(if (value.phase == BootPhase.READY) BootStage.SERVICES else BootStage.NETWORK, now)
        return next.copy(progress = value, end = if (value.phase == BootPhase.FAILED) BootEnd.FAILED else null)
    }

    fun tick(now: Long) = if (end == null && now - began > MAX_MS) copy(end = BootEnd.TIMEOUT) else this

    companion object {
        const val MAX_MS = 10 * 60_000L
        const val LATE_AFTER = 240L
    }
}
