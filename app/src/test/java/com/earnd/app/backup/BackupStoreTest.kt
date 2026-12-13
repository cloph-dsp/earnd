package com.earnd.app.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupStoreTest {

    @Test fun danglingPhotoIdsOnlyAbsentNonBlank() {
        val rows = listOf(
            1L to "a.jpg",
            2L to "missing.jpg",
            3L to "",
            4L to "   ",
            5L to "dir/c.jpg",
            6L to "dir/gone.jpg",
        )
        val dangling = danglingPhotoIds(rows) { it == "a.jpg" || it == "c.jpg" }
        assertEquals(listOf(2L, 6L), dangling)
    }

    @Test fun danglingPhotoIdsEmptyWhenAllPresent() {
        val rows = listOf(1L to "a.jpg", 2L to "b.jpg")
        assertEquals(emptyList<Long>(), danglingPhotoIds(rows) { true })
    }
}
