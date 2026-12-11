package app.clearreposts

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView

/**
 * Walks through the TikTok Reposts viewer one video at a time:
 * open Share -> tap "Remove repost" -> confirm it is gone -> swipe.
 * Instead of sleeping for fixed times, it checks the screen many times a second
 * and acts as soon as the next button shows up.
 */
class RepostCleanerService : AccessibilityService() {

    companion object { @Volatile var instance: RepostCleanerService? = null }

    private enum class Step { FIND_SHARE, FIND_REMOVE, CONFIRM }

    private val handler = Handler(Looper.getMainLooper())
    private val tiktok = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
    private val maxMisses = 5

    private var current = Step.FIND_SHARE
    private var since = 0L
    private var misses = 0
    private var speed = Speed.FAST
    private var removeL = emptyList<String>()
    private var shareL = emptyList<String>()
    private var overlay: TextView? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!Controller.running) return
            val next = try { step() } catch (e: Exception) { Controller.update("Error: ${e.message}"); 1000L }
            if (Controller.running) handler.postDelayed(this, next)
        }
    }

    fun kick() {
        speed = Prefs.speed(this)
        removeL = Prefs.get(this, "remove", Prefs.DEF_REMOVE)
        shareL = Prefs.get(this, "share", Prefs.DEF_SHARE)
        misses = 0
        handler.removeCallbacksAndMessages(null)
        go(Step.FIND_SHARE)
        showOverlay()
        handler.postDelayed(tick, 1200) // let TikTok come to the front
    }

    fun halt() {
        handler.removeCallbacksAndMessages(null)
        hideOverlay()
    }

    private fun go(s: Step) { current = s; since = SystemClock.uptimeMillis() }

    private fun waited() = SystemClock.uptimeMillis() - since

    /** Does one check and returns how long to wait before the next one. */
    private fun step(): Long {
        val root = rootInActiveWindow
        if (root == null || root.packageName?.toString() !in tiktok) {
            if (Controller.status != "Waiting for TikTok…") Controller.update("Waiting for TikTok…")
            go(Step.FIND_SHARE)
            return 500
        }
        return when (current) {
            Step.FIND_SHARE -> {
                val share = findByLabel(root, shareL)
                when {
                    share != null -> { clickNode(share); go(Step.FIND_REMOVE); speed.poll }
                    waited() > speed.sheetTimeout -> miss("No share button")
                    else -> speed.poll
                }
            }
            Step.FIND_REMOVE -> {
                val remove = findByLabel(root, removeL)
                when {
                    remove != null -> { clickNode(remove); go(Step.CONFIRM); speed.poll }
                    waited() > speed.sheetTimeout -> {
                        performGlobalAction(GLOBAL_ACTION_BACK) // close the share sheet
                        miss("Not a repost")
                    }
                    else -> speed.poll
                }
            }
            Step.CONFIRM -> when {
                findByLabel(root, removeL) == null -> {
                    Controller.removed++
                    misses = 0
                    Controller.update("Clearing…")
                    next(250)
                }
                waited() > 3000 -> {
                    Controller.stop("TikTok didn't confirm a removal. It may be limiting you, so wait a while.")
                    0
                }
                else -> speed.poll
            }
        }
    }

    private fun miss(why: String): Long {
        misses++
        if (misses >= maxMisses) {
            Controller.stop("Done. Removed ${Controller.removed}. ($why)")
            return 0
        }
        Controller.update("$why, skipping")
        return next(200)
    }

    /** Swipes after [delay], then pauses so the next video can load. */
    private fun next(delay: Long): Long {
        handler.postDelayed({ swipeNext() }, delay)
        go(Step.FIND_SHARE)
        return delay + 120 + speed.settle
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

    override fun onServiceConnected() { instance = this; Controller.update("Ready") }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() {
        halt()
        instance = null
        Controller.stop("Service turned off")
        super.onDestroy()
    }

    /** Exact label match on visible nodes only (avoids "123 shares" and off-screen videos). */
    private fun findByLabel(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>(); q.add(root)
        while (q.isNotEmpty()) {
            val n = q.removeFirst()
            val t = n.text?.toString()?.trim()?.lowercase()
            val d = n.contentDescription?.toString()?.trim()?.lowercase()
            val match = (t != null && t in labels) ||
                (d != null && (d in labels || labels.any { d.startsWith("$it,") || d.startsWith("$it.") }))
            if (match && n.isVisibleToUser) return n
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
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 120)).build(), null, null)
    }

    /** Small floating pill over TikTok: live count, tap to stop. */
    private fun showOverlay() {
        if (overlay != null) return
        val d = resources.displayMetrics.density
        val pill = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable().apply { setColor(0xEE6D4AFF.toInt()); cornerRadius = 100 * d }
            setOnClickListener { Controller.stop("Stopped. Removed ${Controller.removed}.") }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (48 * d).toInt() }
        getSystemService(WindowManager::class.java).addView(pill, lp)
        overlay = pill
        refreshOverlay()
    }

    fun refreshOverlay() { overlay?.text = "${Controller.removed} removed  |  Stop" }

    private fun hideOverlay() {
        overlay?.let { getSystemService(WindowManager::class.java).removeView(it) }
        overlay = null
    }
}