package com.earnd.app.widgets

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure cap for the tasks widget: at most 30 rows shown, the rest reported as overflow. */
class WidgetTasksTest {
    private fun row(id: Long) = WidgetTasks.Row(id, "t$id", overdue = false, whenLabel = "")

    @Test
    fun capUnder30() {
        val all = (1L..29L).map { row(it) }
        val s = WidgetTasks.cap(all)
        assertEquals(all, s.rows)
        assertEquals(0, s.overflow)
    }

    @Test
    fun capAt30() {
        val all = (1L..30L).map { row(it) }
        val s = WidgetTasks.cap(all)
        assertEquals(all, s.rows)
        assertEquals(0, s.overflow)
    }

    @Test
    fun capOverPreservesOrder() {
        val all = (1L..35L).map { row(it) }
        val s = WidgetTasks.cap(all)
        assertEquals((1L..30L).toList(), s.rows.map { it.id })
        assertEquals(5, s.overflow)
    }
}
