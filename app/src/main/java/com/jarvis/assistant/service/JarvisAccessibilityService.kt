package com.jarvis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * UI automation used *only* while JARVIS is carrying out a task the user asked for.
 * It never reacts to events on its own. All methods are no-ops if the user has not
 * enabled the service in Settings → Accessibility.
 */
class JarvisAccessibilityService : AccessibilityService() {

    @Volatile var foregroundPackage: String? = null
        private set

    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { foregroundPackage = it }
        }
    }

    fun root(): AccessibilityNodeInfo? = rootInActiveWindow

    suspend fun waitForPackage(pkg: String, timeoutMs: Long = 6000): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (rootInActiveWindow?.packageName?.toString() != pkg) delay(150)
            true
        } ?: false

    suspend fun waitForNode(timeoutMs: Long = 4000, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        withTimeoutOrNull(timeoutMs) {
            var found: AccessibilityNodeInfo? = null
            while (found == null) {
                found = rootInActiveWindow?.let { find(it, predicate) }
                if (found == null) delay(150)
            }
            found
        }

    fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child, predicate)?.let { return it }
        }
        return null
    }

    fun findAll(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean, out: MutableList<AccessibilityNodeInfo> = mutableListOf()): List<AccessibilityNodeInfo> {
        if (predicate(node)) out += node
        for (i in 0 until node.childCount) node.getChild(i)?.let { findAll(it, predicate, out) }
        return out
    }

    fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.isEnabled) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = n.parent
        }
        return tapCenter(node)
    }

    private fun tapCenter(node: AccessibilityNodeInfo): Boolean {
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null)
    }

    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = find(root) { it.isScrollable } ?: return false
        return scrollable.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    // ---- Screen snapshots for the agent ------------------------------------------------------

    /** One interactive or readable element in a [ScreenSnapshot]. */
    data class Element(val id: Int, val role: String, val label: String, val flags: List<String>, val bounds: Rect, val node: AccessibilityNodeInfo)

    data class ScreenSnapshot(val pkg: String, val elements: List<Element>, val width: Int, val height: Int) {
        /** Compact text the model reads: one line per element, with a coarse position. */
        fun render(maxElements: Int = 140): String = buildString {
            append("App: ").append(pkg).append(". Elements (id role \"label\" flags @x,y):\n")
            elements.take(maxElements).forEach { e ->
                append('[').append(e.id).append("] ").append(e.role)
                if (e.label.isNotEmpty()) append(" \"").append(e.label).append('"')
                if (e.flags.isNotEmpty()) append(" (").append(e.flags.joinToString(",")).append(')')
                append(" @").append(e.bounds.centerX()).append(',').append(e.bounds.centerY()).append('\n')
            }
            if (elements.size > maxElements) append("… ").append(elements.size - maxElements).append(" more; scroll or ask for a screenshot.\n")
        }
    }

    @Volatile var lastSnapshot: ScreenSnapshot? = null
        private set

    /** Captures the active window as numbered elements. IDs are valid until the next snapshot. */
    fun snapshot(): ScreenSnapshot? {
        val root = rootInActiveWindow ?: return null
        val metrics = resources.displayMetrics
        val out = mutableListOf<Element>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || out.size >= 400) return
            if (!n.isVisibleToUser) return
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val hint = if (android.os.Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.trim().orEmpty() else ""
            val interactive = n.isClickable || n.isLongClickable || n.isEditable || n.isScrollable || n.isCheckable
            val own = listOf(text, desc).filter { it.isNotEmpty() }.distinct().joinToString(" / ")
            if (interactive || own.isNotEmpty()) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (!r.isEmpty && r.right > 0 && r.bottom > 0 && r.left < metrics.widthPixels && r.top < metrics.heightPixels) {
                    // Unlabelled buttons usually carry their label in a child.
                    val label = (own.ifEmpty { if (n.isEditable) hint else childText(n) }).take(80)
                    val role = when {
                        n.isEditable -> "input"
                        n.isCheckable -> if (n.className?.contains("Switch") == true) "switch" else "checkbox"
                        n.isScrollable -> "scroll"
                        n.isClickable || n.isLongClickable -> if (n.className?.contains("Button") == true || label.length < 30) "button" else "item"
                        else -> "text"
                    }
                    val flags = buildList {
                        if (n.isEditable && n.isFocused) add("focused")
                        if (n.isCheckable) add(if (n.isChecked) "on" else "off")
                        if (!n.isEnabled) add("disabled")
                        if (n.isPassword) add("password")
                        if (n.isSelected) add("selected")
                        if (n.isLongClickable && !n.isClickable) add("long-press")
                    }
                    // Plain text inside a clickable parent is already part of the parent's label.
                    val redundant = role == "text" && out.lastOrNull()?.let { p -> p.role != "text" && p.bounds.contains(r) && p.label.contains(label) } == true
                    if (!redundant && (label.isNotEmpty() || role != "text")) out += Element(out.size + 1, role, label, flags, r, n)
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return ScreenSnapshot(root.packageName?.toString().orEmpty(), out, metrics.widthPixels, metrics.heightPixels).also { lastSnapshot = it }
    }

    private fun childText(n: AccessibilityNodeInfo, budget: Int = 3): String {
        val parts = mutableListOf<String>()
        fun walk(c: AccessibilityNodeInfo, d: Int) {
            if (parts.size >= budget || d > 4) return
            (c.text ?: c.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
            for (i in 0 until c.childCount) c.getChild(i)?.let { walk(it, d + 1) }
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, 1) }
        return parts.distinct().joinToString(" · ")
    }

    /** Element from the last snapshot, if it is still on screen. */
    fun element(id: Int): Element? = lastSnapshot?.elements?.firstOrNull { it.id == id }?.takeIf { it.node.refresh() && it.node.isVisibleToUser }

    fun longPress(node: AccessibilityNodeInfo): Boolean {
        if (node.isLongClickable && node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 700)).build(), null, null)
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null)
    }

    /** Finger swipe across the middle of the screen (for pagers, stories, maps, lists without scroll actions). */
    fun swipe(direction: String): Boolean {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
        val (x1, y1, x2, y2) = when (direction) {
            "up" -> listOf(w / 2, h * 0.75f, w / 2, h * 0.25f)     // content moves up = scroll down
            "down" -> listOf(w / 2, h * 0.25f, w / 2, h * 0.75f)
            "left" -> listOf(w * 0.85f, h / 2, w * 0.15f, h / 2)
            else -> listOf(w * 0.15f, h / 2, w * 0.85f, h / 2)
        }
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 350)).build(), null, null)
    }

    /** Presses the keyboard's action key (Search, Go, Send, Done) on the focused field. API 30+. */
    fun imeEnter(node: AccessibilityNodeInfo): Boolean =
        android.os.Build.VERSION.SDK_INT >= 30 && node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)

    fun scrollNode(node: AccessibilityNodeInfo, forward: Boolean): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isScrollable) return n.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            n = n.parent
        }
        return false
    }

    /** JPEG of the screen, scaled to [maxSide] px on its long side. API 30+; null if unavailable or the app blocks capture. */
    suspend fun screenshotJpeg(maxSide: Int = 1024, quality: Int = 70): ByteArray? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        return withTimeoutOrNull(4000) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val bytes = runCatching {
                            val hw = android.graphics.Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                            result.hardwareBuffer.close()
                            val soft = hw!!.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            val scale = maxSide.toFloat() / maxOf(soft.width, soft.height)
                            val scaled = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(soft, (soft.width * scale).toInt(), (soft.height * scale).toInt(), true) else soft
                            java.io.ByteArrayOutputStream().use { out -> scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out); out.toByteArray() }
                        }.getOrNull()
                        if (cont.isActive) cont.resumeWith(Result.success(bytes))
                    }
                    override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resumeWith(Result.success(null)) }
                })
            }
        }
    }

    /** Visible text on screen, top to bottom, for "what's on my screen" / verification. */
    fun visibleText(limit: Int = 80): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        return findAll(root, { n -> !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank() })
            .mapNotNull { (it.text ?: it.contentDescription)?.toString()?.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(limit)
    }

    companion object {
        @Volatile var instance: JarvisAccessibilityService? = null
            private set
    }
}
