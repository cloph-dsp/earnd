package com.earnd.app.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Pins what Earnd must never do to the phone, and what a release must keep. */
class SystemMannersTest {
    private val app: File = run {
        val cwd = File(System.getProperty("user.dir"))
        if (File(cwd, "app").isDirectory) File(cwd, "app") else cwd
    }
    private val sources = File(app, "src").walk()
        .filter { it.extension in setOf("kt", "xml") && !it.path.contains("${File.separator}test${File.separator}") }
        .toList()

    @Test
    fun nothingForcesTheScreenOrientation() {
        val forcing = Regex("screenOrientation|requestedOrientation|ACCELEROMETER_ROTATION|USER_ROTATION")
        assertTrue(sources.isNotEmpty())
        for (f in sources) assertFalse("${f.name} must follow the user's rotation setting", forcing.containsMatchIn(f.readText()))
    }

    @Test
    fun releaseKeepsTheRemoteReceiver() {
        assertTrue(File(app, "src/main/AndroidManifest.xml").readText().contains(".remote.RemoteReceiver"))
        val release = File(app, "src/release/AndroidManifest.xml")
        assertFalse(release.isFile && release.readText().contains("RemoteReceiver"))
    }
}
