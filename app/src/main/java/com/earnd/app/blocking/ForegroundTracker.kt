package com.earnd.app.blocking

/**
 * The app in front, as the accessibility service last saw it. Used where a decision must not ask the
 * user to be interrupted: an alarm that opens over a voice recording pauses it and loses the take.
 */
object ForegroundTracker {
    @Volatile var packageName: String? = null
        private set

    fun set(pkg: String?) { packageName = pkg }
}
