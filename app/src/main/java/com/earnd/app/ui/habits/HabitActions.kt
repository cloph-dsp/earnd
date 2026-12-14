package com.earnd.app.ui.habits

import com.earnd.app.ServiceLocator

/** Small UI-side helpers around HabitService. */
object HabitActions {
    /** Undoes a check-in, removes its photo, and returns minutes that are owed because they were already spent. */
    suspend fun undo(checkInId: Long): Int {
        val undone = ServiceLocator.habitService.undoCheckIn(checkInId)
        // PhotoStore strips any path components, so a stored "../" name can never delete outside photos/.
        runCatching { ServiceLocator.photoStore.delete(undone.photoPath) }
        return undone.owedMin
    }
}
