package com.earnd.app.alarms

import com.earnd.app.data.entity.OwnerKind

/**
 * Pure recovery decision for a ring interrupted by process death. The service persists the raw
 * `KIND|id|deadlineEpochMs` value at ring start; on the next process start a future deadline
 * re-rings for the remainder, a past one posts the missed notice, and none (or a malformed
 * value, which parses to none) does nothing. Parsing never throws.
 */
object RingRecovery {
    const val KEY = "ring.owner"

    enum class Decision { RERING, MISSED, NOOP }

    data class Stored(val kind: OwnerKind, val id: Long, val deadline: Long)

    fun serialize(kind: OwnerKind, id: Long, deadline: Long): String = "${kind.name}|$id|$deadline"

    fun parse(raw: String?): Stored? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split('|')
        if (parts.size != 3) return null
        val kind = runCatching { OwnerKind.valueOf(parts[0]) }.getOrNull() ?: return null
        val id = parts[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val deadline = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
        return Stored(kind, id, deadline)
    }

    fun decide(stored: Stored?, now: Long): Decision = when {
        stored == null -> Decision.NOOP
        stored.deadline > now -> Decision.RERING
        else -> Decision.MISSED
    }

    fun decide(raw: String?, now: Long): Decision = decide(parse(raw), now)
}
