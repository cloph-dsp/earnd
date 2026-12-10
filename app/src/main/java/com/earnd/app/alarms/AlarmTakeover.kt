package com.earnd.app.alarms

/**
 * Whether an alarm may open its own screen. A nudge must never pause the app the user is working in:
 * opening the alarm activity over a voice recording (or a call, a camera, navigation) stops the work
 * and loses it. The ring notification is high importance and carries the full-screen intent, which
 * Android itself launches only when the screen is off or the phone is locked, so a heads-up plus the
 * sound is enough while the phone is in the user's hand.
 */
object AlarmTakeover {
    fun takesOver(interactive: Boolean, locked: Boolean, foreground: String?, self: String): Boolean =
        // Screen off or locked: the alarm has to become the screen, there is no app in front.
        !interactive || locked ||
            // The service is off or nothing was seen: keep the old, louder behaviour.
            foreground == null || foreground == self
}
