package dev.forgesworn.kithmoot.storage

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.swipeDown
import androidx.test.espresso.action.ViewActions.swipeUp
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.platform.app.InstrumentationRegistry

/** Whole-activity acceptance uses Android's accessibility tree and real clock.
 * No Compose test dispatcher replaces the app's asynchronous state collectors. */
internal class RecoveryUi(
    private val useSwipeFallback: Boolean = true,
    private val freshNodes: Boolean = false,
    private val declineBackgroundBatteryAsk: Boolean = false,
) {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** Confirm the chosen radio option before the next accessibility action. */
    fun checked(label: String): Boolean {
        var node = nodes().firstOrNull { it.text?.toString() == label }
        while (node != null) {
            if (node.isCheckable) return node.isChecked
            if (node.isClickable) return node.isSelected || (0 until node.childCount)
                .mapNotNull(node::getChild).any { it.isCheckable && it.isChecked }
            node = node.parent
        }
        return false
    }

    fun await(description: String, timeoutMs: Long = 60_000, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!declineNotificationAsk() && !predicate()) {
            if (SystemClock.uptimeMillis() >= deadline) {
                throw AssertionError("Timed out waiting for $description. Visible UI:\n" + nodes().mapNotNull {
                    (it.text ?: it.contentDescription ?: it.hintText)?.toString()
                }.joinToString("\n"))
            }
            SystemClock.sleep(50)
        }
    }

    // The previous debug test APK raises the same alignment warning on each
    // launch. A second UiAutomation client would interrupt the active test.
    // Acknowledge only this old test package's warning for this one launch.
    private var pendingOldWarning = InstrumentationRegistry.getArguments()
        .getString("previousTesterWarning") == "true"

    private fun acknowledgeOldWarning() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        check(app.packageName == "dev.forgesworn.kithmoot.mlstest")
        check(app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode == 279L)
        val dialog = nodes()
        if (dialog.any { it.packageName?.toString() != "android" }) return
        val text = dialog.joinToString(" ") { it.text?.toString().orEmpty() }
        if (!listOf("16 KB", "debuggable", "lib/arm64-v8a/libjnidispatch.so: RELRO segment not aligned",
                "libvmls_ffi.so", "Don't show again").all { it in text }) return
        val ok = dialog.singleOrNull { it.text?.toString() == "OK" && it.isClickable &&
            it.isVisibleToUser && it.isEnabled && it.className?.toString() == "android.widget.Button" } ?: return
        if (ok.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            pendingOldWarning = false
            InstrumentationRegistry.getInstrumentation().sendStatus(0,
                Bundle().apply { putString("stream", "Previous tester 16 KB notice acknowledged once\n") })
        }
    }

    /**
     * The first room opened asks about notifications (see KithMootApp), and
     * on a fresh install or after a restart it can be up whatever the test is
     * waiting for: its dialog window hides the screen beneath from the tree.
     * Declined as a person would. Always false, so the wait goes on.
     */
    private fun declineNotificationAsk(): Boolean {
        if (pendingOldWarning) acknowledgeOldWarning()
        // A hosted emulator can show an unrelated Pixel Launcher ANR over
        // our resumed Activity. Close only that exact framework-owned dialog
        // on an emulator. A KithMoot ANR/crash remains visible and fails.
        if (android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) {
            val visible = nodes()
            val launcherAnr = visible.any { it.packageName?.toString() == "android" &&
                it.text?.toString() in setOf("Pixel Launcher isn't responding", "Pixel Launcher isn’t responding") }
            if (launcherAnr) {
                val close = visible.firstOrNull { it.packageName?.toString() == "android" &&
                    it.text?.toString() == "Close app" && it.isClickable && it.isVisibleToUser }
                if (close?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                    println("Emulator fixture: closed external Pixel Launcher ANR dialog")
            }
        }
        if (nodes().any { it.text?.toString() == "Know when someone writes" }) {
            button("Not now")?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        // Call journeys can surface this OS question during teardown. This
        // explicit fixture choice denies the exception; it never grants one.
        if (declineBackgroundBatteryAsk && nodes().any { it.text?.toString() == "Let app always run in background?" }) {
            button("Deny")?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        return false
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        // Dynamic labels may otherwise be read from UiAutomation's node cache.
        // Opt in where a lifecycle test must observe the current rendered control.
        if (freshNodes) automation.clearCache()
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            result += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        automation.rootInActiveWindow?.let(::visit)
        return result
    }

    fun hasText(text: String) = nodes().any { it.isVisibleToUser && it.text?.toString() == text }
    fun enabled(text: String) = button(text)?.isEnabled == true
    fun hasDescription(text: String) = nodes().any { it.isVisibleToUser && it.contentDescription?.toString() == text }

    fun descriptionBounds(text: String): Rect = Rect().also { bounds ->
        nodes().first { it.isVisibleToUser && it.contentDescription?.toString() == text }.getBoundsInScreen(bounds)
    }

    private fun button(text: String): AccessibilityNodeInfo? = nodes().asSequence()
        .filter { it.text?.toString() == text || it.contentDescription?.toString() == text }
        .mapNotNull { child ->
            var node: AccessibilityNodeInfo? = child
            while (node != null && !node.isClickable) node = node.parent
            node?.takeIf { !it.isEditable && it.isVisibleToUser }
        }.firstOrNull()

    private fun field(label: String): AccessibilityNodeInfo? = nodes().firstOrNull { node ->
        node.isEditable && node.isVisibleToUser && (
            node.hintText?.toString() == label || node.text?.toString() == label ||
                (0 until node.childCount).any { node.getChild(it)?.text?.toString() == label }
            )
    }

    private fun <T> reveal(find: () -> T?): T {
        find()?.let { return it }
        // A fresh instrumentation process can attach before Compose exposes
        // its scroll container. Do not spend the backward scroll attempts on
        // an empty tree and then scroll past the heading as it first appears.
        await("rendered screen content") { find() != null || nodes().any { it.isScrollable } }
        // Home controls can sit above or below the current scroll position.
        repeat(8) {
            find()?.let { return it }
            val scroll = scrollContainer() ?: return@repeat
            if (scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) SystemClock.sleep(120)
            find()?.let { return it }
            if (useSwipeFallback) runCatching { onView(isRoot()).perform(swipeDown()) }
            SystemClock.sleep(120)
        }
        // Down the page first, then back up: a long page can have been left scrolled past the control.
        repeat(24) { attempt ->
            find()?.let { return it }
            val scroll = scrollContainer() ?: return@repeat
            val forward = attempt < 12
            val direction = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (scroll.performAction(direction)) SystemClock.sleep(120)
            find()?.let { return it }
            if (useSwipeFallback && forward) runCatching { onView(isRoot()).perform(swipeUp()) }
            SystemClock.sleep(120)
        }
        var found: T? = null
        await("visible control") { found = find(); found != null }
        return found!!
    }

    private fun scrollContainer(): AccessibilityNodeInfo? = nodes()
        .filter { it.isScrollable }
        .maxByOrNull { node -> Rect().also(node::getBoundsInScreen).height() }

    fun click(text: String) {
        // Locate the control even while an asynchronous operation keeps it
        // disabled. Scrolling past it then waiting at the bottom misses the
        // later enabled state, particularly with animations disabled in CI.
        reveal { button(text) }
        await("$text to become enabled") { button(text)?.isEnabled == true }
        // Recomposition can replace a node or move it outside the scroll
        // viewport between lookup and dispatch. Reveal it again if it moved;
        // the same visible, enabled control still has to accept the action.
        await("$text to accept a click") {
            val target = button(text) ?: reveal { button(text) }
            target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    /**
     * Clicks the [text] control in the card that shows [card], for lists whose cards repeat the same
     * control. A card is the nearest container around the control that holds a text containing
     * [marker], so a card's own label is never confused with a neighbour's.
     */
    fun clickInCard(text: String, card: String, marker: String) {
        fun texts(node: AccessibilityNodeInfo): List<String> =
            listOfNotNull(node.text?.toString()) + (0 until node.childCount).flatMap { i -> node.getChild(i)?.let(::texts).orEmpty() }
        fun target(): AccessibilityNodeInfo? = nodes().asSequence()
            .filter { it.text?.toString() == text || it.contentDescription?.toString() == text }
            .mapNotNull { child ->
                var node: AccessibilityNodeInfo? = child
                while (node != null && !node.isClickable) node = node.parent
                node?.takeIf { !it.isEditable && it.isVisibleToUser }
            }
            .firstOrNull { control ->
                var container = control.parent
                while (container != null && texts(container).none { it.contains(marker) }) container = container.parent
                container != null && texts(container).any { it.contains(marker) && it.contains(card) }
            }
        reveal { target() }
        await("$text in $card to accept a click") {
            val node = target() ?: reveal { target() }
            node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }

    /** The system back gesture, as a person pressing back: one page up in Settings. */
    fun back() {
        check(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)) { "Back was refused" }
    }

    fun replace(label: String, value: String, awaitValue: Boolean = false) {
        reveal { field(label) }
        // As with click: a field found mid-recomposition, or while home is
        // briefly busy, can refuse the first attempt. Re-query until it takes.
        await("$label to accept text") {
            val target = field(label)
            if (awaitValue && target?.text?.toString() == value) return@await true
            // A multiline field reached through lazy task detail may accept
            // an accessibility action before its editor has focus. Exercise
            // the same focused editor a person taps and verify its value.
            if (awaitValue && target?.isFocused == false) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            target?.isEnabled == true && target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }) && !awaitValue
        }
    }

    fun assertEnabled(text: String, enabled: Boolean) {
        reveal { button(text) }
        // Error text can render before entry's Main-thread finally block
        // releases the busy guard. Observe the resulting control state.
        await("$text enabled must be $enabled") { button(text)?.isEnabled == enabled }
    }

    /** Home is Chats: its bottom bar or rail says "Chats" in every state, first run included. */
    fun home() {
        reveal { nodes().firstOrNull { it.isVisibleToUser && it.text?.toString() == "Chats" } }
        await("home to finish loading") { hasText("Chats") && !hasDescription("Loading rooms") }
    }

    /** Settings: the rail's item on a tablet, else the account menu at the end of the Chats bar. */
    fun openSettings() {
        if (hasText("Settings")) { click("Settings"); return }
        reveal { accountMenu() }
        await("account menu to accept a click") { accountMenu()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }
        click("Settings")
    }

    private fun accountMenu(): AccessibilityNodeInfo? = nodes().asSequence()
        .filter { it.contentDescription?.toString()?.startsWith("Account menu") == true }
        .mapNotNull { child ->
            var node: AccessibilityNodeInfo? = child
            while (node != null && !node.isClickable) node = node.parent
            node?.takeIf { it.isVisibleToUser && it.isEnabled }
        }.firstOrNull()

    /** The New room form: on the first-run page it is already there; otherwise
     *  the New room button opens the New sheet, whose first item opens the form. */
    fun newRoom() {
        if (hasText("Room name (optional)")) return
        click("New room")
        await("the New sheet or the form") { hasText("Room name (optional)") || hasText("Open an invite link…") }
        if (!hasText("Room name (optional)")) click("New room")
    }

    /** Projects: the first-run page's Projects button, else the New sheet's New project…. */
    fun openProjects() {
        if (hasText("Projects")) { click("Projects"); return }
        click("New room")
        click("New project…")
    }

    /** A long press on the row or control showing [text]: a chat row's menu, which has no visible button. */
    fun longClick(text: String) {
        reveal { button(text) }
        await("$text to accept a long press") {
            val target = button(text) ?: reveal { button(text) }
            target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        }
    }

    fun room() = await("room controls") { hasDescription("Back to chats") }
}
