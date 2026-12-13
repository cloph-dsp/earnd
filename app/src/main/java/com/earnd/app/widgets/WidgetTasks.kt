package com.earnd.app.widgets

import com.earnd.app.ServiceLocator
import com.earnd.app.domain.DateTimeFormats
import com.earnd.app.domain.TaskBucket
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest

/** Pending top-level tasks for the widget: overdue, today, undated, then upcoming with their date. */
internal object WidgetTasks {
    /** [whenLabel] is empty for today/undated tasks, otherwise a short date. */
    data class Row(val id: Long, val title: String, val overdue: Boolean, val whenLabel: String)

    /** At most [MAX_ROWS] rows shown; [overflow] counts the rest. */
    data class State(val rows: List<Row>, val overflow: Int = 0)

    private const val MAX_ROWS = 30
    private val ORDER = listOf(TaskBucket.OVERDUE, TaskBucket.TODAY, TaskBucket.NO_DATE, TaskBucket.UPCOMING)

    fun cap(all: List<Row>): State =
        State(rows = all.take(MAX_ROWS), overflow = maxOf(0, all.size - MAX_ROWS))

    /**
     * Live rows; Room re-emits whenever the task table changes. Resubscribes per day like
     * WidgetHabit.observe: observeBucket classifies at emission, so a plain combine would keep
     * yesterday's buckets past midnight when nothing writes to the DB.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(): Flow<State> {
        val svc = ServiceLocator.taskService
        return WidgetHabit.days().flatMapLatest { day ->
            combine(ORDER.map { bucket -> svc.observeBucket(bucket) }) { lists ->
                cap(
                    lists.flatMapIndexed { i, list ->
                        val bucket = ORDER[i]
                        list.filter { it.parentId == null && it.completedAt == null }
                            .sortedWith(compareBy({ it.dueEpochDay ?: Long.MAX_VALUE }, { it.dueMinuteOfDay ?: -1 }))
                            .map { t ->
                                val label = when (bucket) {
                                    TaskBucket.OVERDUE, TaskBucket.UPCOMING -> t.dueEpochDay?.let { shortDate(it, day) } ?: ""
                                    else -> ""
                                }
                                Row(t.id, t.title, bucket == TaskBucket.OVERDUE, label)
                            }
                    }.distinctBy { it.id },
                )
            }
        }
    }

    suspend fun load(): State = observe().first()

    /** Weekday within the coming week, otherwise the date in the user's format. */
    private fun shortDate(epochDay: Long, today: Long): String {
        val fmt = DateTimeFormats.current
        return if (epochDay in (today + 1)..(today + 6)) {
            LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault()))
        } else {
            fmt.formatDate(epochDay)
        }
    }
}
