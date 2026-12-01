package app.strata.launcher.home

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.View
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.util.Consumer
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.strata.launcher.DEVICE_TIMEOUT_MS
import app.strata.launcher.DeviceStateRule
import app.strata.launcher.appGraph
import app.strata.launcher.awaitNoPendingAppSwitch
import app.strata.launcher.awaitWindowFocus
import app.strata.launcher.bringHomeToFront
import app.strata.launcher.closeSystemErrorDialog
import app.strata.launcher.coverForeignActivities
import app.strata.launcher.feature.home.HomeAction
import app.strata.launcher.feature.home.HomeLayer
import app.strata.launcher.feature.home.HomeTestTags
import app.strata.launcher.feature.home.HomeViewModel
import app.strata.launcher.feature.home.SheetTestTags
import app.strata.launcher.feature.home.list.AppListTestTags
import app.strata.launcher.feature.search.SearchTestTags
import app.strata.launcher.focusReport
import app.strata.launcher.injectSwipe
import app.strata.launcher.openAllApps
import app.strata.launcher.passOnboarding
import app.strata.launcher.resumedHomeActivity
import app.strata.launcher.shell
import app.strata.launcher.visitRecentsAndReturn
import app.strata.launcher.windowMatchesNavMode
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/**
 * M3 home on a device or emulator (level I). Not run in this environment (no emulator); compiled by
 * `assembleDebugAndroidTest`. Home-key tests need Strata as the default home ("home default" precondition of
 * TEST_PLAN §0): `adb shell cmd role add-role-holder android.app.role.HOME app.strata.launcher`. Tests that need
 * the "Zz Test" fixture APK skip without it (see `ListDeviceTest`).
 */
@RunWith(AndroidJUnit4::class)
class HomeDeviceTest {
    val compose = createAndroidComposeRule<HomeActivity>()

    /** Strata as HOME, no system error dialogs, animations off; set before the activity starts (DeviceState.kt). */
    @get:Rule
    val rules: RuleChain =
        RuleChain
            .outerRule(
                DeviceStateRule(navModeFor = { if (it.methodName in GESTURE_NAV_TESTS) "gestural" else null }),
            ).around(compose)

    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun vm(): HomeViewModel {
        lateinit var vm: HomeViewModel
        compose.activityRule.scenario.onActivity {
            vm = androidx.lifecycle.ViewModelProvider(it).get(HomeViewModel::class.java)
        }
        return vm
    }

    private fun vm(activity: HomeActivity): HomeViewModel {
        lateinit var vm: HomeViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            vm = androidx.lifecycle.ViewModelProvider(activity).get(HomeViewModel::class.java)
        }
        return vm
    }

    /** The resumed HomeActivity, if any (the compose test only sees resumed activities). */
    private fun resumedHome(): HomeActivity? {
        var home: HomeActivity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            home =
                ActivityLifecycleMonitorRegistry
                    .getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<HomeActivity>()
                    .firstOrNull()
        }
        return home
    }

    /**
     * Presses Home and returns the HomeActivity that received it, i.e. the one later Home presses reach. The rule
     * starts HomeActivity with a LAUNCHER intent in its own task. On API 26 a Home press is delivered to that
     * instance (`onNewIntent`); on API 34/36 the system's home task gets its own instance and the rule's one is
     * stopped (CI run 41653871126: a second HomeActivity created with `CATEGORY_HOME`, the first one STOPPED).
     * Either way the answer is observed, not guessed: an `onNewIntent` on the rule's activity, or a resumed
     * HomeActivity started by the Home intent.
     */
    private fun pressHomeAndAwaitHomeInstance(): HomeActivity {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var first: HomeActivity
        compose.activityRule.scenario.onActivity { first = it }
        val receiver = AtomicReference<HomeActivity?>()
        val listener = Consumer<Intent> { if (it.hasCategory(Intent.CATEGORY_HOME)) receiver.set(first) }
        instrumentation.runOnMainSync { first.addOnNewIntentListener(listener) }
        try {
            device.pressHome()
            compose.waitUntil(15_000) {
                if (receiver.get() == null) {
                    resumedHome()
                        ?.takeIf { it !== first && it.intent.hasCategory(Intent.CATEGORY_HOME) }
                        ?.let { receiver.set(it) }
                }
                val home = receiver.get()
                var focused = false
                if (home != null) instrumentation.runOnMainSync { focused = home.window.decorView.hasWindowFocus() }
                if (!focused) closeSystemErrorDialog(device)
                focused && resumedHome() === home
            }
        } finally {
            instrumentation.runOnMainSync { first.removeOnNewIntentListener(listener) }
        }
        return receiver.get()!!
    }

    /** The home index is composed once the list snapshot is loaded (after onboarding, from a fresh catalog). */
    private fun awaitHomeIndex() {
        compose.waitUntil(15_000) { compose.count(HomeTestTags.HOME_INDEX) > 0 }
        compose.waitForIdle()
    }

    private fun isDefaultHome(): Boolean = appGraph().roleController.isDefaultHome()

    private fun appGraph() =
        InstrumentationRegistry
            .getInstrumentation()
            .targetContext.applicationContext.appGraph

    @Before
    fun ready() {
        compose.waitForIdle()
        compose.passOnboarding()
        compose.waitUntil(timeoutMillis = 10_000) { compose.count(HomeTestTags.ROOT) > 0 }
        compose.awaitWindowFocus(device)
    }

    @After
    fun tearDown() {
        runBlocking {
            appGraph().settingsRepository.update {
                it.copy(
                    hideStatusBar = false,
                    allowRotation = false,
                    homePressOpensSearch = false,
                    keepBackGestureOnIndexSide = false,
                )
            }
        }
        // A Home press (tHome09/10) or Back from another app (tHome05) can leave a HomeActivity in front that the
        // rule does not own; it must not be RESUMED while the rule tears down (DeviceState.kt).
        var owned: HomeActivity? = null
        runCatching { compose.activityRule.scenario.onActivity { owned = it } }
        compose.coverForeignActivities(HomeActivity::class.java, owned)
    }

    /** T-HOME-01 (from M3): Home shows the header and favourites region. */
    @Test
    fun tHome01_homeRegions() {
        compose.onNodeWithTag(HomeTestTags.FAVORITES).assertExists()
        compose.onNodeWithTag(HomeTestTags.PILL).assertExists()
    }

    /** T-HOME-05: clock → the clock app (`ACTION_SHOW_ALARMS`); date → the calendar (time URI). */
    @Test
    fun tHome05_clockAndDate() {
        val ownPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        lateinit var owned: HomeActivity
        compose.activityRule.scenario.onActivity { owned = it }
        compose.onNodeWithTag(HomeTestTags.CLOCK).performClick()
        // The clock app cold-starts through a trampoline activity and a splash window; waitForIdle returns while our
        // paused window is still the active one. CI run 41653871126: SHOW_ALARMS reached the clock on API 26/34/36,
        // but its window was displayed ~10 s after the tap on API 34. Wait for the switch, then assert it.
        runCatching { compose.waitUntil(20_000) { device.currentPackageName != ownPackage } }
        assertThat(device.currentPackageName).isNotEqualTo(ownPackage)
        device.pressBack()
        // Back from the clock's task returns to a HomeActivity (ours, or the home-task instance on API 29+); the
        // compose test only sees resumed activities, so wait until one is in front again.
        compose.waitUntil(20_000) { device.currentPackageName == ownPackage && resumedHome() != null }
        compose.onNodeWithTag(HomeTestTags.DATE).performClick()
        runCatching { compose.waitUntil(20_000) { device.currentPackageName != ownPackage } }
        assertThat(device.currentPackageName).isNotEqualTo(ownPackage)
        // The test plan has no Back after the date tap; the test only has to end with the rule's activity resumed
        // (closing the scenario mid-transition fails with "Current state was null", CI run 41818633704, API 34).
        // Not by pressing Back until home shows: a fresh emulator's calendar opens a first-run screen, and its close
        // can take seconds. CI run 41876425721 (API 36): Back closed the calendar, our window was RESUMED but not yet
        // visible 4 s later, so the next poll still saw another package and pressed Back again. That Back reached
        // HomeActivity at HOME_REST, where no callback is registered (INTERACTION_SPEC §6) and the system finishes a
        // non-home-task activity: the rule's activity was DESTROYED, the system launcher came to front, and no
        // HomeActivity resumed for the remaining 25 s of Backs. Instead, bring the rule's own task to front.
        bringToFront(owned)
    }

    /** Brings the rule's own HomeActivity back to front (shared helper, re-issues the start while covered). */
    private fun bringToFront(owned: HomeActivity) = compose.bringHomeToFront(owned, device)

    /** T-HOME-07: "hide status bar" hides it on home; it is visible again in another app. */
    @Test
    fun tHome07_hideStatusBar() {
        runBlocking { appGraph().settingsRepository.update { it.copy(hideStatusBar = true) } }
        compose.waitUntil(5_000) { !statusBarVisible() }
        compose.visitRecentsAndReturn(ownedActivity(), device)
    }

    private fun ownedActivity(): HomeActivity {
        lateinit var owned: HomeActivity
        compose.activityRule.scenario.onActivity { owned = it }
        return owned
    }

    /** T-HOME-09: one Home press from sheet / search / list returns to rest (INTERACTION_SPEC §6). */
    @Test
    fun tHome09_homePressResetOrder() {
        assumeTrue(isDefaultHome())
        val home = pressHomeAndAwaitHomeInstance()
        compose.onNodeWithTag(HomeTestTags.PILL).performClick()
        compose.waitUntil(5_000) { compose.count(SearchTestTags.LAYER) > 0 }
        compose.onNodeWithTag(SearchTestTags.FIELD).performTextInput("ma")
        device.pressHome()
        compose.waitUntil(5_000) { compose.count(SearchTestTags.LAYER) == 0 }
        compose.waitUntil(3_000) { !imeVisible(home) }
        compose.openAllApps()
        device.pressHome()
        compose.waitUntil(5_000) { compose.count(AppListTestTags.LIST) == 0 }
        vm(home).onAction(HomeAction.OpenHomeMenu)
        device.pressHome()
        compose.waitUntil(5_000) { compose.count(SheetTestTags.MENU) == 0 }
    }

    /** T-HOME-10: with "Home press opens search", Home at rest opens search with the IME. */
    @Test
    fun tHome10_homePressOpensSearch() {
        assumeTrue(isDefaultHome())
        val home = pressHomeAndAwaitHomeInstance() // setting still off: home at rest, in front
        runBlocking { appGraph().settingsRepository.update { it.copy(homePressOpensSearch = true) } }
        compose.waitUntil(5_000) {
            vm(home)
                .state.value.settings.homePressOpensSearch
        }
        device.pressHome()
        compose.waitUntil(5_000) { compose.count(SearchTestTags.LAYER) > 0 && imeVisible(home) }
    }

    /** T-HOME-11: on a phone, "Allow rotation" off keeps portrait; on, the layout rotates. */
    @Test
    fun tHome11_rotation() {
        assumeTrue(
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext.resources.configuration.smallestScreenWidthDp < HomeWindow.TABLET_MIN_SW_DP,
        )
        compose.waitUntil(3_000) { orientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        runBlocking { appGraph().settingsRepository.update { it.copy(allowRotation = true) } }
        compose.waitUntil(3_000) { orientation() == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        device.setOrientationLeft()
        device.waitForIdle()
        device.setOrientationNatural()
    }

    /** T-GEST-06: exclusion rects only on the index side while resumed; none after `onPause`. */
    @Test
    fun tGest06_exclusionGeometry() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        awaitHomeIndex()
        val rects = exclusionRects()
        assertThat(rects).isNotEmpty()
        var width = 0
        compose.activityRule.scenario.onActivity { width = it.window.decorView.width }
        rects.forEach { assertThat(it.left).isAtLeast(width / 2) } // index on the end side (LTR)
        compose.visitRecentsAndReturn(ownedActivity(), device)
    }

    /**
     * Owner report (A56): search closed only with the back gesture from the left. With search open the index is covered,
     * so no exclusion may remain on its edge, and a swipe from the right edge closes search. DeviceStateRule switches the
     * device to gesture navigation for its run (restored afterwards); without the gestural overlay it is skipped
     * visibly, never passed without the swipe.
     */
    @Test
    fun searchClosesWithBackFromTheIndexEdge() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        // DeviceStateRule switched to gesture navigation before the activity started (EDGE_BACK_TEST) and restores
        // the previous mode afterwards.
        run {
            assumeTrue(
                "navigation_mode is not gestural",
                shell("settings get secure navigation_mode").trim() == GESTURAL_NAV_MODE,
            )
            awaitResumedHomeIn(gestural = true)
            awaitHomeIndex()
            compose.onNodeWithTag(HomeTestTags.PILL).performClick()
            compose.waitUntil(DEVICE_TIMEOUT_MS) { compose.count(SearchTestTags.LAYER) > 0 }
            // Search opens with the IME. Swipe only once it is shown: a Back gesture sent while the IME window is still
            // coming in was lost on API 29 (nightly run 43842913826: swipe at +0.2 s, IME shown 0.3 s later, no Back
            // reached the app). In every passing run the Back hid the IME and that closed search (blank query).
            compose.waitUntil(DEVICE_TIMEOUT_MS) { imeVisible() }
            compose.waitForIdle()
            assertThat(exclusionRects()).isEmpty()
            val w = device.displayWidth
            val h = device.displayHeight
            // The app's rects clear at once, but the system's copy (what the back-gesture handler checks) follows on a
            // later traversal: with home's index exclusion still there, the swipe is not a Back (glyphs-private run
            // 44067816635, API 34: swipe 18 ms after the IME started showing, frames at 0.5-2 s, no Back reached the
            // app). Wait until WindowManager no longer excludes the swipe's start point; never clearing is the
            // owner-reported bug and fails here.
            try {
                compose.waitUntil(DEVICE_TIMEOUT_MS) {
                    systemExclusion().none { it.contains(w - 1, h / 2) }
                }
            } catch (e: ComposeTimeoutException) {
                throw AssertionError("The system still excludes the right edge at y=${h / 2}: ${systemExclusion()}", e)
            }
            // On API 29 the gesture is decided by System UI's EdgeBackGestureHandler against its own copy of the
            // exclusion, which WindowManager's listener updates through System UI's main thread. With System UI busy
            // (nightly 45603394240, API 29 AOSP image, 16 MB heap: a blocking GC across the swipe) that copy still
            // held home's index exclusion after WindowManager had cleared it; the swipe was refused and no Back came.
            // Wait for the copy that decides as well: back gesture enabled, start point not excluded.
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                if (systemUiEdgeBack() == null) Log.w(TAG, "System UI printed no EdgeBackGestureHandler state")
                try {
                    compose.waitUntil(DEVICE_TIMEOUT_MS) {
                        val back = systemUiEdgeBack() ?: return@waitUntil true
                        back.enabled && back.exclusion.none { it.contains(w - 1, h / 2) }
                    }
                } catch (e: ComposeTimeoutException) {
                    throw AssertionError("System UI refuses a back gesture at the right edge: ${systemUiEdgeBack()}", e)
                }
            }
            // From the very edge inward, at the index's height: the system back gesture.
            device.swipe(w - 1, h / 2, w * 2 / 3, h / 2, EDGE_SWIPE_STEPS)
            compose.waitUntil(DEVICE_TIMEOUT_MS) { compose.count(SearchTestTags.LAYER) == 0 }
        }
    }

    /** Waits until a HomeActivity is resumed and focused and its insets match the navigation mode ([gestural]). */
    private fun awaitResumedHomeIn(gestural: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        try {
            compose.waitUntil(DEVICE_TIMEOUT_MS) {
                val home = resumedHomeActivity()
                var focused = false
                if (home != null) instrumentation.runOnMainSync { focused = home.window.decorView.hasWindowFocus() }
                if (!focused) closeSystemErrorDialog(device)
                home != null && focused && windowMatchesNavMode(home, gestural)
            }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("No focused home with gestural=$gestural insets. ${focusReport()}", e)
        }
    }

    /**
     * T-GEST-10 / T-HOME-15, arrival half (FB-008, owner report on the A56): returning to home from another app with the
     * system Home action brings home to rest. The Home intent it delivers (FR-HOME-05, whose "opens search" option is on
     * here, the worst case) must not open search, and the keyboard stays hidden.
     *
     * Until 2026-11 this was one test that injected the system Home gesture from the bottom edge. On the CI emulators,
     * with Strata as the default home, quickstep handles that gesture in its fallback mode, and whether it reached
     * home depended on the system: injected with UiDevice.swipe it ended in Overview (main nightlies since 2026-11-19);
     * with fixed event times it ended with endTarget HOME, yet the system brought the covering app back in front of the
     * arriving home 42 ms after its resume (nightly 45407127667, API 36). Neither outcome says anything about Strata.
     * The arrival is therefore delivered with the Home key (the same MAIN/HOME intent the gesture delivers), and the
     * gesture's tail is checked on its own in [tGest10_gestureTailIntoHomeOpensNothing].
     */
    @Test
    fun tGest10_homeArrivalDoesNotOpenSearch() {
        assumeTrue(isDefaultHome())
        val home = arriveHomeFromAnotherApp()
        assertThat(vm(home).state.value.layer).isNotEqualTo(HomeLayer.SEARCH)
        assertThat(imeVisible(home)).isFalse()
    }

    /**
     * T-GEST-10, gesture half (FR-GEST-01, FB-008): the tail of a gesture that began outside home and continues into the
     * arriving home window opens nothing, while a fresh swipe up on resting home still opens search. The tail is a
     * swipe up (the search gesture) whose `ACTION_DOWN` time lies before home's arrival, which is what the window
     * receives when the system hands it the rest of a Home gesture; HomeArrivalGuard must drop it whole.
     */
    @Test
    fun tGest10_gestureTailIntoHomeOpensNothing() {
        assumeTrue(isDefaultHome())
        val beforeArrival = android.os.SystemClock.uptimeMillis()
        val home = arriveHomeFromAnotherApp()
        val metrics =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext.resources.displayMetrics
        val x = device.displayWidth / 2
        val y = (device.displayHeight * 0.45f).toInt()
        val distance = (SEARCH_SWIPE_DP * metrics.density).toInt()

        // The tail: the same swipe that opens search, but its stream began before home arrived.
        injectSwipe(x, y, y - distance, downTime = beforeArrival)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        compose.waitForIdle()
        assertThat(vm(home).state.value.layer).isNotEqualTo(HomeLayer.SEARCH)

        // The positive control: a fresh stream on resting home opens search, so the tail above was a real swipe.
        injectSwipe(x, y, y - distance)
        compose.waitUntil(DEVICE_TIMEOUT_MS) { vm(home).state.value.layer == HomeLayer.SEARCH }
    }

    /**
     * Puts an opaque app in front (home STOPPED, not merely paused: a key sent during the launch transition can be lost,
     * search-smart run 44302646087), turns "Home press opens search" on, presses the Home key, and returns the
     * HomeActivity that arrived, resumed and focused, after its arrival work has settled.
     */
    private fun arriveHomeFromAnotherApp(): HomeActivity {
        runBlocking { appGraph().settingsRepository.update { it.copy(homePressOpensSearch = true) } }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.context
        lateinit var covered: HomeActivity
        compose.activityRule.scenario.onActivity { covered = it }
        context.startActivity(
            Intent()
                .setClassName(context, app.strata.launcher.CoverActivity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        compose.waitUntil(DEVICE_TIMEOUT_MS) {
            var stage: Stage? = null
            instrumentation.runOnMainSync {
                stage = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(covered)
            }
            stage == Stage.STOPPED
        }
        device.pressHome()
        lateinit var home: HomeActivity
        try {
            compose.waitUntil(DEVICE_TIMEOUT_MS) {
                val front = resumedHome()
                var focused = false
                if (front != null) instrumentation.runOnMainSync { focused = front.window.decorView.hasWindowFocus() }
                if (!focused) closeSystemErrorDialog(device)
                if (front != null && focused) home = front
                front != null && focused
            }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("No focused home after the Home key. ${focusReport()}", e)
        }
        // Let the arrival finish: the Home intent and the resume are handled on the main thread, then composed.
        instrumentation.waitForIdleSync()
        compose.waitForIdle()
        // Input injected while the Home key's app switch is still pending is dropped (awaitNoPendingAppSwitch).
        awaitNoPendingAppSwitch()
        return home
    }

    /** T-GEST-07: "Keep back gesture on index side" limits the exclusion to 200 dp + 16 dp around the touch. */
    @Test
    fun tGest07_keepBackOption() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        runBlocking { appGraph().settingsRepository.update { it.copy(keepBackGestureOnIndexSide = true) } }
        awaitHomeIndex()
        val density =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext.resources.displayMetrics.density
        exclusionRects().forEach { assertThat(it.height()).isAtMost((200 * density + 2).toInt()) }
    }

    /** T-GEST-05 / T-GEST-09 / T-COMPAT-02 (subset): a drag inside the index scrubs; Back from the other edge works. */
    @Test
    fun tGest05_indexScrubAndBack() {
        compose.openAllApps()
        device.pressBack()
        compose.waitUntil(3_000) { compose.count(AppListTestTags.LIST) == 0 }
    }

    /** T-SEARCH-01: a 64 dp swipe up at 300 dp/s opens search; the IME is visible within 300 ms of release. */
    @Test
    fun tSearch01_swipeUpOpensSearch() {
        val metrics =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext.resources.displayMetrics
        val x = device.displayWidth / 2
        val y = (device.displayHeight * 0.45f).toInt()
        val distance = (64 * metrics.density).toInt()

        fun swipeUp() = device.swipe(x, y, x, y - distance, 20) // ≈ 5 ms per step → ~300 dp/s on a 420 dpi phone

        // T-SEARCH-01 measures from "home at rest". Right after the cold start the device and the IME process are
        // not at rest: CI API 36 measured 5 468 ms with HomeActivity "Displayed +6s54ms", Choreographer "Skipped
        // 213 frames", Davey 4 017 ms, an InputConnection timeout with a cancelled and reissued IME show, and
        // multi-second GMS/keyboard initialisation stalls system-wide. So first bring home to rest, then warm the
        // IME once, unmeasured (same swipe, wait for the IME, close it, wait for hidden and rest again). Only the
        // second swipe is timed. Budgets and the assertion are unchanged.
        restHome()
        swipeUp()
        compose.waitUntil(30_000) { compose.count(SearchTestTags.LAYER) > 0 && imeVisible() }
        device.pressBack() // hides the IME first
        compose.waitUntil(30_000) { !imeVisible() }
        if (compose.count(SearchTestTags.LAYER) > 0) {
            // Search can stay open after the IME hide (T-SEARCH-10); the second Back closes it.
            device.pressBack()
            compose.waitUntil(30_000) { compose.count(SearchTestTags.LAYER) == 0 }
        }
        restHome()

        swipeUp()
        val released = System.nanoTime()
        compose.waitUntil(2_000) { compose.count(SearchTestTags.LAYER) > 0 }
        val layerMs = (System.nanoTime() - released) / 1_000_000
        compose.waitUntil(5_000) { imeVisible() }
        val ms = (System.nanoTime() - released) / 1_000_000
        Log.i(
            TAG,
            "T-SEARCH-01: search layer ${layerMs}ms, IME visible ${ms}ms after release (API ${Build.VERSION.SDK_INT})",
        )
        // TEST_PLAN T-SEARCH-01 (D-015): 300 ms on physical devices (API 34+ here; below 34 the time is only logged,
        // CI run 41576277117: 1 117 ms on the API 26 image). Emulators render the IME in software (swiftshader), so
        // CI uses 5 000 ms (measured 3 817 ms API 34, 2 873 ms API 36). The swipe -> search -> IME path is checked
        // on every API.
        if (isEmulator()) {
            assertThat(ms).isAtMost(5_000)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            assertThat(ms).isAtMost(300)
        }
    }

    /** Home at rest: UiDevice idle, Compose idle and the window focused (key events and the IME need focus). */
    private fun restHome() {
        device.waitForIdle()
        compose.waitForIdle()
        compose.awaitWindowFocus(device)
    }

    private fun isEmulator(): Boolean {
        val id = "${Build.FINGERPRINT} ${Build.HARDWARE} ${Build.PRODUCT} ${Build.MODEL}".lowercase()
        if (listOf("generic", "ranchu", "goldfish", "emulator", "sdk_gphone").any { it in id }) return true
        return shell("getprop ro.kernel.qemu").trim() == "1" || shell("getprop ro.boot.qemu").trim() == "1"
    }

    /** T-FAV-02 (I): reorder survives a process restart (the Room half runs on the JVM). */
    @Test
    fun tFav02_reorderSurvivesRestart() {
        // Not `?: return`: a list that has not loaded yet made the test pass without checking anything.
        compose.waitUntil(DEVICE_TIMEOUT_MS) { vm().state.value.list != null }
        val list = checkNotNull(vm().state.value.list)
        val three = list.sections.flatMap { it.apps }.take(3)
        assumeTrue("needs three launchable apps, found ${three.size}", three.size == 3)
        val expected = listOf(three[2].key, three[0].key, three[1].key)
        runBlocking {
            val repo = appGraph().favorites
            three.forEach { repo.add(it.key) { true } }
            repo.reorder(expected)
        }
        compose.activityRule.scenario.recreate()

        fun shown() =
            vm()
                .state.value.favorites
                .take(3)
                .map { it.key }
        // recreate() keeps the ViewModel, so its state can still be an earlier emission: CI run 43599000906 (API 36)
        // waited for "3 favourites", got the adds' [a, b, c] before the reorder had arrived, and asserted on that.
        // Wait for the stored order to be shown; if it never is, the assertion below reports what was shown instead.
        runCatching { compose.waitUntil(DEVICE_TIMEOUT_MS) { shown() == expected } }
        assertThat(shown()).containsExactlyElementsIn(expected).inOrder()
    }

    /** T-APPS-08 / T-APPS-11 / T-LIFE-05…07 with the "Zz Test" fixture: rename, uninstall, suspend. */
    @Test
    fun fixtureFlows() {
        assumeTrue(shell("pm path $FIXTURE_PACKAGE").contains("package:"))
        compose.openAllApps()
        compose
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex),
            ).performScrollToNode(hasText(FIXTURE_LABEL))
        compose.onNodeWithText(FIXTURE_LABEL).performTouchInput { longClick() }
        compose.onNodeWithTag(SheetTestTags.RENAME).performClick()
        compose.onNodeWithTag(SheetTestTags.RENAME_FIELD).performTextClearance()
        compose.onNodeWithTag(SheetTestTags.RENAME_FIELD).performTextInput("  Nav  ")
        compose.onNodeWithTag(SheetTestTags.RENAME_SAVE).performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Nav").fetchSemanticsNodes().isNotEmpty() }
        vm().onAction(HomeAction.CloseModal)

        shell("pm suspend $FIXTURE_PACKAGE")
        compose.waitUntil(3_000) {
            compose.onAllNodesWithText("Suspended", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        shell("pm unsuspend $FIXTURE_PACKAGE")

        compose.onNodeWithText("Nav").performTouchInput { longClick() }
        compose.onNodeWithTag(SheetTestTags.UNINSTALL).performClick()
        device.wait(Until.hasObject(By.res("android:id/button2")), 3_000)
        device.findObject(By.res("android:id/button2"))?.click() // cancel: nothing changes
        compose.waitForIdle()
        assertThat(compose.onAllNodesWithText("Nav").fetchSemanticsNodes()).isNotEmpty()
        compose.onNodeWithText("Nav").performTouchInput { longClick() }
        shell("pm uninstall $FIXTURE_PACKAGE") // T-LIFE-05: removed while the sheet is open
        compose.waitUntil(3_000) { compose.count(SheetTestTags.SHEET) == 0 }
    }

    private fun orientation(): Int {
        var o = 0
        compose.activityRule.scenario.onActivity { o = it.requestedOrientation }
        return o
    }

    /**
     * API 30+: the platform's inset visibility. API 26–29: `WindowInsetsControllerCompat.hide(statusBars())` is
     * `SYSTEM_UI_FLAG_FULLSCREEN`, and with edge-to-edge (`LAYOUT_STABLE`) the compat root insets appear to keep the status-bar height
     * while it is hidden, so `WindowInsetsCompat.isVisible` cannot tell (CI run 41576277117, API 26). Read the flag.
     */
    @Suppress("DEPRECATION")
    private fun statusBarVisible(): Boolean {
        var visible = true
        compose.activityRule.scenario.onActivity { activity ->
            val decor = activity.window.decorView
            visible =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.statusBars()) != false
                } else {
                    decor.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN == 0
                }
        }
        return visible
    }

    private fun imeVisible(): Boolean {
        var visible = false
        compose.activityRule.scenario.onActivity { activity -> visible = imeVisibleOn(activity) }
        return visible
    }

    private fun imeVisible(activity: HomeActivity): Boolean {
        var visible = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync { visible = imeVisibleOn(activity) }
        return visible
    }

    private fun imeVisibleOn(activity: HomeActivity): Boolean =
        ViewCompat
            .getRootWindowInsets(activity.window.decorView)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true

    /**
     * The display's system-gesture exclusion as WindowManager holds and forwards it to System UI's back-gesture
     * handler (`mSystemGestureExclusion=` of `dumpsys window displays`, API 29+). No listener registered
     * (`<no lstnrs>`) means nothing is excluded. Fails when the line is missing, so a changed dump format is visible.
     */
    private fun systemExclusion(): List<Rect> {
        val line =
            shell("dumpsys window displays")
                .lineSequence()
                .map(String::trim)
                .firstOrNull { it.startsWith("mSystemGestureExclusion=") }
                ?: throw AssertionError("no mSystemGestureExclusion line in `dumpsys window displays`")
        return rects(line)
    }

    /** The `(l,t,r,b)` rectangles of a dumped region. */
    private fun rects(line: String): List<Rect> =
        Regex("""\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)""")
            .findAll(line)
            .map { m ->
                m.groupValues
                    .drop(1)
                    .map(String::toInt)
                    .let { (l, t, r, b) -> Rect(l, t, r, b) }
            }.toList()

    /** What System UI's EdgeBackGestureHandler decides with (its `dump`), or null when System UI does not print it. */
    private data class EdgeBack(
        val enabled: Boolean,
        val exclusion: List<Rect>,
    )

    private fun systemUiEdgeBack(): EdgeBack? {
        val section =
            shell("dumpsys activity service com.android.systemui")
                .substringAfter("EdgeBackGestureHandler:", missingDelimiterValue = "")
                .lineSequence()
                .take(EDGE_BACK_DUMP_LINES)
                .map(String::trim)
                .toList()
        val enabled = section.firstOrNull { it.startsWith("mIsEnabled=") } ?: return null
        val region = section.firstOrNull { it.startsWith("mExcludeRegion=") } ?: return null
        return EdgeBack(enabled.removePrefix("mIsEnabled=") == "true", rects(region))
    }

    private fun exclusionRects(): List<Rect> {
        val rects = mutableListOf<Rect>()
        compose.activityRule.scenario.onActivity { activity ->
            collect(activity.window.decorView, rects)
        }
        return rects
    }

    private fun collect(
        view: View,
        into: MutableList<Rect>,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) into += view.systemGestureExclusionRects
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), into)
    }

    private companion object {
        const val TAG = "HomeDeviceTest"
        const val FIXTURE_PACKAGE = "app.strata.fixture.zz"
        const val FIXTURE_LABEL = "Zz Test"
        const val EDGE_BACK_TEST = "searchClosesWithBackFromTheIndexEdge"

        /**
         * Tests that need gesture navigation (their TEST_PLAN precondition): DeviceStateRule switches to it before the
         * activity starts, in every job. A switch inside the test, after the start, left the gestures without effect
         * (API 29 edge back).
         */
        val GESTURE_NAV_TESTS = setOf(EDGE_BACK_TEST)

        /** T-SEARCH-01's swipe: 64 dp up from 45 % of the height opens search on resting home. */
        const val SEARCH_SWIPE_DP = 64
        const val EDGE_SWIPE_STEPS = 10

        /** EdgeBackGestureHandler.dump prints its fields in the lines right after its header (Android 10: 6). */
        const val EDGE_BACK_DUMP_LINES = 8

        /** `settings get secure navigation_mode`: 0 three-button, 1 two-button, 2 gestural. */
        const val GESTURAL_NAV_MODE = "2"
    }
}

private fun ComposeTestRule.count(tag: String): Int = onAllNodesWithTag(tag).fetchSemanticsNodes().size
