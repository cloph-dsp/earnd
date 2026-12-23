package com.earnd.app.blocking

import android.content.Context
import android.media.AudioManager
import com.earnd.app.domain.CountRules

/** Whether a call (phone or VoIP) is ringing or going on right now. Needs no permission. */
object CallGuard {
    fun busy(context: Context): Boolean = CountRules.callBusy(
        null,
        runCatching { context.getSystemService(AudioManager::class.java)?.mode }.getOrNull(),
    )
}
