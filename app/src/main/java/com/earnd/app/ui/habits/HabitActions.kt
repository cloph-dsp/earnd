package com.earnd.app.ui.habits

import com.earnd.app.ServiceLocator
import java.io.File

/** Small UI-side helpers around HabitService. */
object HabitActions {
    /** Undoes a check-in, removes its photo, and returns minutes that are owed because they were already spent. */
    suspend fun undo(checkInId: Long): Int {
        val undone = ServiceLocator.habitService.undoCheckIn(checkInId)
        val path = undone.photoPath
        if (path != null) {
            val f = File(path).let { if (it.isAbsolute) it else File(File(ServiceLocator.appContext.filesDir, "photos"), path) }
            runCatching { f.delete() }
        }
        return undone.owedMin
    }
}
