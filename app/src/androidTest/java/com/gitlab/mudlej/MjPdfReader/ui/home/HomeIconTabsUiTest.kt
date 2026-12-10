// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.home

import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.gitlab.mudlej.MjPdfReader.R
import com.gitlab.mudlej.MjPdfReader.data.Preferences
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home: its tabs are icons (Diary, To-dos, Library, Review); Comments is no tab but opens from the
 * menu, over the tabs, and Back returns to the tab underneath; Agent notes and the viewer are next to the title, and
 * the Library has no PDF button at the bottom right. Screens:
 * /data/local/tmp/home-icons.png and /data/local/tmp/home-comments.png.
 */
class HomeIconTabsUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun theTabsAreIconsAndCommentsOpensFromTheMenu() {
        val context = instrumentation.targetContext
        val preferences = Preferences(androidx.preference.PreferenceManager.getDefaultSharedPreferences(context))
        val previousTab = preferences.getHomeTab()
        val unseenId = "test-${com.gitlab.mudlej.MjPdfReader.testing.TestRunIdentity.id}-unseen"
        try {
            // Past the first start: neither the intro nor What's new covers Home.
            preferences.setFirstInstall(false)
            preferences.setLastSeenVersionCode(com.gitlab.mudlej.MjPdfReader.BuildConfig.VERSION_CODE)
            preferences.setShowFeaturesDialog(false)
            preferences.setHomeTab(HomeTab.LIBRARY)
            ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                fun await(label: String, predicate: (HomeActivity) -> Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 15_000
                    var ready = false
                    while (!ready && SystemClock.uptimeMillis() < deadline) {
                        scenario.onActivity { ready = runCatching { predicate(it) }.getOrDefault(false) }
                        if (!ready) SystemClock.sleep(100)
                    }
                    assertTrue(label, ready)
                }
                fun currentTab(activity: HomeActivity) =
                    HomeActivity::class.java.getDeclaredMethod("currentTab").apply { isAccessible = true }.invoke(activity) as HomeTab
                fun screen(path: String) {
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(1_000)
                    instrumentation.uiAutomation.executeShellCommand("screencap -p $path").close()
                    SystemClock.sleep(1_000)
                }
                scenario.onActivity { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    val tabs = activity.findViewById<TabLayout>(R.id.homeTabs)
                    assertEquals(4, tabs.tabCount)
                    val shown = (0 until tabs.tabCount).map { tabs.getTabAt(it)!! }
                    shown.forEach { tab ->
                        assertTrue("no name on the tab", tab.text.isNullOrEmpty())
                        assertNotNull("an icon on the tab", tab.icon)
                    }
                    assertEquals(listOf("Diary", "To-dos", "Library", "Review"), shown.map { it.contentDescription.toString() })
                    assertEquals(2, tabs.selectedTabPosition)
                }
                await("Agent notes is next to the title") { it.findViewById<View>(R.id.homeAgentNotesButton).isShown }
                // The viewer is next to it, and no PDF button is left at the bottom right of the Library.
                scenario.onActivity { activity ->
                    assertTrue(activity.findViewById<View>(R.id.homeViewerButton).isShown)
                    assertEquals("Open PDF viewer", activity.findViewById<View>(R.id.homeViewerButton).contentDescription.toString())
                    val root = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                    fun fabs(view: View): List<View> = (if (view is com.google.android.material.floatingactionbutton.FloatingActionButton && view.isShown) listOf(view) else emptyList()) +
                        ((view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).flatMap { fabs(group.getChildAt(it)) } } ?: emptyList())
                    assertTrue("no button at the bottom right of the Library", fabs(root).isEmpty())
                }
                // Black as search and the menu, and in line with them; a blue dot while a new note waits.
                scenario.onActivity { activity ->
                    val onSurface = com.google.android.material.color.MaterialColors.getColor(activity.findViewById(R.id.homeTitle), com.google.android.material.R.attr.colorOnSurface)
                    listOf(R.id.homeAgentNotesButton, R.id.homeViewerButton, R.id.homeSearchButton).forEach { id ->
                        val button = activity.findViewById<android.widget.ImageView>(id)
                        assertEquals("${activity.resources.getResourceEntryName(id)} is black", onSurface, button.imageTintList!!.defaultColor)
                    }
                    fun glyphCenterY(id: Int): Float {
                        val button = activity.findViewById<android.widget.ImageView>(id)
                        val bitmap = android.graphics.Bitmap.createBitmap(button.width, button.height, android.graphics.Bitmap.Config.ARGB_8888)
                        button.drawable.mutate().let { drawable ->
                            val canvas = android.graphics.Canvas(bitmap)
                            canvas.translate(button.paddingLeft.toFloat(), button.paddingTop.toFloat())
                            canvas.concat(button.imageMatrix)
                            drawable.draw(canvas)
                        }
                        val rows = (0 until bitmap.height).filter { y -> (0 until bitmap.width).any { x -> android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 128 } }
                        return (rows.first() + rows.last()) / 2f
                    }
                    val search = glyphCenterY(R.id.homeSearchButton)
                    val density = activity.resources.displayMetrics.density
                    // The viewer on the search icon's line; Agent notes a little under it, by the title.
                    val viewerOff = (glyphCenterY(R.id.homeViewerButton) - search) / density
                    assertTrue("the viewer is ${viewerOff}dp off the search icon's line", kotlin.math.abs(viewerOff) <= 1f)
                    val notesOff = (glyphCenterY(R.id.homeAgentNotesButton) - search) / density
                    assertTrue("Agent notes is ${notesOff}dp under the search icon's line", notesOff in 0.5f..2f)
                }
                instrumentation.runOnMainSync {
                    com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteUnseen.arrived(context, listOf(unseenId))
                }
                await("a new note puts a dot on Agent notes") { it.findViewById<View>(R.id.homeAgentNotesDot).isShown }
                screen("/data/local/tmp/home-icons.png")
                instrumentation.runOnMainSync {
                    com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteUnseen.opened(context, unseenId)
                }
                await("the dot goes once it is opened") { !it.findViewById<View>(R.id.homeAgentNotesDot).isShown }

                // The menu has Comments, and no Agent notes.
                scenario.onActivity { it.findViewById<View>(R.id.homeMenuButton).performClick() }
                fun menuRow(id: Int): View? = android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .firstNotNullOfOrNull { it.findViewById<View>(id) }
                await("the menu shows Comments") { menuRow(R.id.commentsRow)?.isShown == true }
                scenario.onActivity { menuRow(R.id.commentsRow)!!.performClick() }
                await("Comments opens over the tabs") { it.findViewById<View>(R.id.commentsPanel).isShown }
                scenario.onActivity { activity ->
                    assertEquals(HomeTab.ANNOTATIONS, currentTab(activity))
                    assertEquals("Comments", activity.findViewById<MaterialToolbar>(R.id.commentsToolbar).title.toString())
                    assertTrue(activity.findViewById<View>(R.id.commentsToolbar).findViewById<View>(R.id.commentsActions) != null)
                }
                await("its list is attached") { it.findViewById<View>(R.id.commentsContainer).let { c -> (c as android.view.ViewGroup).childCount == 1 } }
                screen("/data/local/tmp/home-comments.png")

                // Back: the Library again.
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                await("Back returns to the Library") { !it.findViewById<View>(R.id.commentsPanel).isShown && currentTab(it) == HomeTab.LIBRARY }
                assertEquals(HomeTab.LIBRARY, preferences.getHomeTab())
            }
        } finally {
            com.gitlab.mudlej.MjPdfReader.data.agentnotes.AgentNoteUnseen.opened(context, unseenId)
            preferences.setHomeTab(previousTab)
        }
    }
}
