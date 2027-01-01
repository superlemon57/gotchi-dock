package io.github.gotchidock

enum class EventKind { CAPTURE, CONNECTED, LOST, BOOT_FAILED }

/** One line of the notification list. Kept in memory only: it holds network names. */
data class Event(
    val id: Long,
    val kind: EventKind,
    val deviceId: String?,
    /** The network of a capture, otherwise the name of the device. */
    val name: String,
    /** Wall clock time on the phone. */
    val at: Long,
    val captureId: String? = null,
)

private const val MAX_EVENTS = 50

/** Newest first. A paired Pi may be hostile, so the list is short and the same news is not repeated. */
fun Live.note(kind: EventKind, deviceId: String?, name: String, at: Long, captureId: String? = null): Live {
    val newest = events.firstOrNull()
    if (newest != null && newest.kind == kind && newest.deviceId == deviceId && newest.captureId == captureId) return this
    val event = Event((newest?.id ?: 0) + 1, kind, deviceId, name, at, captureId)
    return copy(events = (listOf(event) + events).take(MAX_EVENTS), unseen = minOf(unseen + 1, MAX_EVENTS))
}
