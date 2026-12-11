package app.clearreposts

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Walks through your TikTok Reposts viewer one video at a time:
 * open Share sheet -> tap "Remove repost" -> swipe to the next video.
 * Labels are editable in the app (Prefs), and "Dump screen" shows what TikTok exposes.
 */
class RepostCleanerService : AccessibilityService() {

    companion object { @Volatile var instance: RepostCleanerService? = null }

    private val handler = Handler(Looper.getMainLooper())
    private var sheetOpened = false
    private var misses = 0
    private var loopOn = false
    private val tiktok = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
    private val maxMisses = 8

    private val tick = object : Runnable {
        override fun run() {
            if (!Controller.running) { loopOn = false; return }
            val d = try { step() } catch (e: Exception) { Controller.update("Error: ${e.message}"); 1500L }
            handler.postDelayed(this, d)
        }
    }

    fun kick() {
        sheetOpened = false; misses = 0
        handler.post { if (!loopOn) { loopOn = true; handler.postDelayed(tick, 2500) } }
    }

    /** Captures every label on screen for 6s from now, so the user can see what TikTok exposes. */
    fun dumpSoon() {
        Controller.update("Switch to TikTok — dumping in 6s…")
        handler.postDelayed({
            val root = rootInActiveWindow
            val sb = StringBuilder("pkg=${root?.packageName}\n")
            if (root != null) collect(root, sb, 0)
            Controller.dump = sb.toString()
            Controller.update("Dump captured (${sb.lines().size} lines) — return to ClearReposts")
        }, 6000)
    }

    private fun collect(n: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        val t = n.text?.toString(); val d = n.contentDescription?.toString()
        if (!t.isNullOrBlank() || !d.isNullOrBlank())
            sb.append("  ".repeat(minOf(depth, 6))).append("[${n.className?.toString()?.substringAfterLast('.')}]")
              .append(if (n.isClickable) " click" else "").append(" text=").append(t).append(" desc=").append(d)
              .append(" id=").append(n.viewIdResourceName).append('\n')
        for (i in 0 until n.childCount) n.getChild(i)?.let { collect(it, sb, depth + 1) }
    }

    override fun onServiceConnected() { instance = this; Controller.update("Service ready") }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        Controller.stop("Service disabled")
        super.onDestroy()
    }

    private fun step(): Long {
        val root = rootInActiveWindow ?: return 1000
        if (root.packageName?.toString() !in tiktok) { Controller.update("Waiting for TikTok…"); return 1500 }

        val removeL = Prefs.get(this, "remove", Prefs.DEF_REMOVE)
        val shareL = Prefs.get(this, "share", Prefs.DEF_SHARE)

        findByLabel(root, removeL)?.let {
            clickNode(it)
            Controller.removed++; misses = 0; sheetOpened = false
            Controller.update("Removed ${Controller.removed} reposts")
            handler.postDelayed({ swipeNext() }, 1000)
            return 2400
        }

        if (!sheetOpened) {
            val share = findByLabel(root, shareL)
            if (share != null) { clickNode(share); sheetOpened = true; return 1300 }
            return miss("No share button found")
        }
        // Sheet open but no "Remove repost" -> not a repost of yours; close and move on.
        performGlobalAction(GLOBAL_ACTION_BACK)
        sheetOpened = false
        return miss("Not a repost, skipping", 700)
    }

    private fun miss(why: String, swipeDelay: Long = 0): Long {
        misses++
        if (misses >= maxMisses) { Controller.stop("Finished: removed ${Controller.removed}. Last note: $why"); return 1000 }
        Controller.update("$why ($misses/$maxMisses)")
        handler.postDelayed({ swipeNext() }, swipeDelay)
        return 1900
    }

    /** Exact label match only (avoids hitting things like "123 shares"). */
    private fun findByLabel(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>(); q.add(root)
        while (q.isNotEmpty()) {
            val n = q.removeFirst()
            val t = n.text?.toString()?.trim()?.lowercase()
            val d = n.contentDescription?.toString()?.trim()?.lowercase()
            if ((t != null && t in labels) || (d != null && (d in labels || labels.any { d.startsWith("$it,") || d.startsWith("$it.") }))) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it) }
        }
        return null
    }

    private fun clickNode(node: AccessibilityNodeInfo) {
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops < 4) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            n = n.parent; hops++
        }
        val r = Rect().also { node.getBoundsInScreen(it) }
        tap(r.exactCenterX(), r.exactCenterY())
    }

    private fun tap(x: Float, y: Float) {
        val p = Path().apply { moveTo(x, y) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
    }

    private fun swipeNext() {
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        val p = Path().apply { moveTo(x, m.heightPixels * 0.75f); lineTo(x, m.heightPixels * 0.25f) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 250)).build(), null, null)
    }
}
