package app.parentcare.core

import java.time.Instant
import java.time.ZoneId

/** Time is injected so every rule can be tested without waiting. */
interface Clock {
    fun now(): Instant
    fun zone(): ZoneId
}

class FixedClock(
    private var instant: Instant,
    private var zone: ZoneId,
) : Clock {
    fun setNow(value: Instant) { instant = value }
    fun setZone(value: ZoneId) { zone = value }
    override fun now(): Instant = instant
    override fun zone(): ZoneId = zone
}
