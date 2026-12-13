package com.earnd.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The JVM tests cover the pure clock helpers, but a regression that swaps the
 * arguments back at the Guard call sites would stay green. Pin the wiring text.
 */
class GuardWiringTest {
    private val repo: File = run {
        val cwd = File(System.getProperty("user.dir"))
        // Gradle runs unit tests with the module dir as cwd; IDEs may use the repo root.
        if (File(cwd, "app").isDirectory) cwd else cwd.parentFile
    }
    private val source =
        File(repo, "app/src/main/java/com/earnd/app/blocking/GuardAccessibilityService.kt").readText()
    private val xmlTokens: Set<String> by lazy {
        val f = File(repo, "app/src/main/res/xml/blocking_accessibility_service.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
        doc.documentElement.getAttribute("android:accessibilityEventTypes")
            .split("|").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    @Test
    fun guardWiresWallAndElapsedSeparately() {
        assertTrue("meterActiveFor must pass wall then elapsed", source.contains("meterActiveFor(it, now, elapsed)"))
        assertTrue("streak must use elapsed with sinceElapsed", source.contains("streakDelta(elapsed, a)"))
        assertTrue("COVERING pause must use elapsed grace", source.contains("shouldPause(since, elapsed, NON_APP_GRACE_MS)"))
        assertTrue("APP branch must keep target on transient", source.contains("keepTargetOnTransient(foregroundPkg, p)"))
    }

    /** xml mask token -> Guard.kt constant: the two must list exactly the same event types. */
    private val tokenToType = mapOf(
        "typeWindowStateChanged" to "TYPE_WINDOW_STATE_CHANGED",
        "typeWindowContentChanged" to "TYPE_WINDOW_CONTENT_CHANGED",
        "typeWindowsChanged" to "TYPE_WINDOWS_CHANGED",
        "typeViewClicked" to "TYPE_VIEW_CLICKED",
        "typeViewLongClicked" to "TYPE_VIEW_LONG_CLICKED",
        "typeViewScrolled" to "TYPE_VIEW_SCROLLED",
        "typeViewTextChanged" to "TYPE_VIEW_TEXT_CHANGED",
        "typeTouchInteractionStart" to "TYPE_TOUCH_INTERACTION_START",
        "typeTouchInteractionEnd" to "TYPE_TOUCH_INTERACTION_END",
        "typeGestureDetectionStart" to "TYPE_GESTURE_DETECTION_START",
        "typeGestureDetectionEnd" to "TYPE_GESTURE_DETECTION_END",
        "typeTouchExplorationGestureStart" to "TYPE_TOUCH_EXPLORATION_GESTURE_START",
        "typeTouchExplorationGestureEnd" to "TYPE_TOUCH_EXPLORATION_GESTURE_END",
    )

    @Test
    fun accessibilityMaskMatchesGuardTypesExactly() {
        assertEquals("xml mask must be exactly the guard's 13 event types", tokenToType.keys, xmlTokens)
        for (type in tokenToType.values) {
            assertTrue("Guard.kt must handle $type", source.contains(type))
        }
        // FOCUSED is programmatic-only: it must stay out of both the mask and the code.
        assertFalse("TYPE_VIEW_FOCUSED must stay out of Guard.kt", source.contains("TYPE_VIEW_FOCUSED"))
        assertFalse("typeViewFocused must stay out of the xml mask", xmlTokens.contains("typeViewFocused"))
    }
}
