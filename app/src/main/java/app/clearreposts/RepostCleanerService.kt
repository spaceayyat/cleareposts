package app.clearreposts

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Event-driven scanner. Accessibility events (main thread) only queue one debounced evaluation on a dedicated
 * engine thread. Decisions live in ScanMachine, observation in Detector; this class performs the chosen action.
 */
class RepostCleanerService : AccessibilityService() {
    companion object {
        @Volatile var instance: RepostCleanerService? = null
        private const val TAG = "ClearReposts"
    }

    private val tiktok = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
    private val shareTerms = listOf("share", "share video", "send to", "partager", "compartir", "teilen", "condividi", "chia sẻ", "مشاركة", "分享", "共有")
    private val removeTerms = listOf("remove repost", "undo repost", "unrepost", "remove reposting", "supprimer le repost", "annuler le repost", "retirer le repost", "eliminar republicación", "quitar repost", "repost entfernen", "repost kaldır", "إزالة إعادة النشر", "إلغاء إعادة النشر", "إزالة إعادة نشر")
    private val repostTerms = listOf("repost", "repost video", "repost again", "repostear", "republicar", "reposter", "erneut posten", "إعادة النشر", "إعادة نشر")
    private val successTerms = listOf("you removed a repost", "repost removed", "removed repost", "you removed this repost", "repost was removed", "vous avez supprimé le repost", "repost supprimé", "eliminaste la republicación", "repost eliminado", "تمت إزالة إعادة النشر", "لقد أزلت إعادة النشر")
    private val chromeTerms = setOf("share", "like", "comment", "comments", "save", "favorite", "follow", "following", "for you", "home", "profile", "inbox", "discover", "مشاركة", "إعجاب", "تعليق", "حفظ", "متابعة", "الرئيسية", "الملف الشخصي")


    private val confirmPhrases = listOf("are you sure", "confirm removal", "remove repost?", "confirm repost removal")
    private val confirmButtons = setOf("confirm", "yes", "remove", "supprimer", "إزالة", "حذف").map(Text::normalize).toSet()

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("clearreposts-engine").apply { start() }
    private val handler = Handler(thread.looper)   // engine thread

    private var machine: ScanMachine? = null
    private var detector: Detector? = null
    private val pending = AtomicBoolean(false)
    private val evTotal = AtomicLong()
    private val evUnneeded = AtomicLong()
    @Volatile private var successAt = 0L
    @Volatile private var successNorm = emptyList<String>()
    private var tapAt = 0L
    private var videoWindowId = -1
    private var overlay: TextView? = null
    private var lastMessage = ""
    private var lastProcessed = -1
    private var cfg = EngineConfig.of(Speed.TURBO)
    private val evalRunnable = Runnable { evaluate() }

    fun kick() {
        handler.post {
            val speed = Prefs.speed(this)
            cfg = EngineConfig.of(speed)
            val removeLabels = Prefs.get(this, "remove", Prefs.DEF_REMOVE)
            val shareLabels = Prefs.get(this, "share", Prefs.DEF_SHARE)
            successNorm = successTerms.map(Text::normalize)
            detector = Detector(
                LabelSet(shareLabels + shareTerms), LabelSet(removeLabels + removeTerms), LabelSet(repostTerms),
                confirmPhrases, confirmButtons, chromeTerms.map(Text::normalize).toSet()
            )
            videoWindowId = -1; tapAt = 0L; successAt = 0L; lastMessage = ""; lastProcessed = -1
            evTotal.set(0); evUnneeded.set(0)
            machine = ScanMachine(cfg) { SystemClock.elapsedRealtime() }
            handler.removeCallbacks(evalRunnable)
            handler.postDelayed(evalRunnable, 300L)
            Controller.update("Turbo scanner starting…")
        }
        main.post { showOverlay() }
    }

    fun halt() {
        handler.removeCallbacksAndMessages(null)
        main.post { hideOverlay() }
    }

    // ---- engine thread ----

    private fun scheduleNext(ms: Long) {
        if (pending.get()) return                 // an event already queued a sooner evaluation
        handler.removeCallbacks(evalRunnable)
        handler.postDelayed(evalRunnable, ms.coerceAtLeast(5L))
    }

    private fun evaluate() {
        pending.set(false)
        val m = machine ?: return
        val d = detector ?: return
        if (!Controller.running || m.state == ScanMachine.State.DONE) return
        val t = SystemClock.elapsedRealtime()
        if (m.idleUntil > t) { scheduleNext(m.idleUntil - t); return }   // pure waiting: no tree access

        val root = rootInActiveWindow
        if (root == null || root.packageName?.toString()?.let { it in tiktok } != true) {
            m.onNotInTikTok(); setMessage("Waiting for TikTok…"); scheduleNext(250L); return
        }
        val before = m.state
        val toast = tapAt > 0L && successAt > tapAt
        val t0 = System.nanoTime()
        val obs = d.observe(root, m.wants(), videoWindowId, toast)
        m.stats.addDetect(System.nanoTime() - t0)

        val action = m.onObservation(obs)
        var failed = false
        when (action) {
            Action.ClickShare -> if (click(d.shareNode)) videoWindowId = d.lastWindowId else failed = true
            Action.ClickRemove -> if (click(d.removeNode)) tapAt = SystemClock.elapsedRealtime() else failed = true
            Action.ClickConfirm -> if (click(d.confirmNode)) tapAt = SystemClock.elapsedRealtime() else failed = true
            Action.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
            Action.Swipe -> { videoWindowId = -1; tapAt = 0L; handler.postDelayed({ swipeNext() }, cfg.swipeDelay) }
            is Action.Stop -> { finish(m, action.reason); return }
            Action.None -> {}
        }
        if (failed) m.onActionFailed()
        if (m.state != before) Log.d(TAG, "video ${m.videoIndex}: $before -> ${m.state} (${action::class.simpleName})")
        publish(m)
        val quick = failed || m.state != before || action != Action.None
        scheduleNext(if (quick) cfg.eventDebounce else m.nextCheckMs())
    }

    private fun publish(m: ScanMachine) {
        Controller.removed = m.removed
        Controller.skipped = m.skipped
        if (m.processed != lastProcessed) {
            lastProcessed = m.processed
            Controller.processed = m.processed
            syncStats(m)
            Controller.perf = m.stats.summary(SystemClock.elapsedRealtime())
        }
        setMessage(m.message)
    }

    private fun syncStats(m: ScanMachine) { m.stats.eventsTotal = evTotal.get(); m.stats.eventsUnneeded = evUnneeded.get() }

    private fun setMessage(s: String) { if (s != lastMessage) { lastMessage = s; Controller.update(s) } }

    private fun finish(m: ScanMachine, reason: String) {
        publish(m); syncStats(m)
        val summary = m.stats.summary(SystemClock.elapsedRealtime())
        Controller.perf = summary
        Log.i(TAG, "$reason\n$summary")
        Controller.stop(reason)
    }

    /** Refuses stale nodes; clicks the node or a small clickable ancestor; coordinate tap only as a last resort. */
    private fun click(node: AccessibilityNodeInfo?): Boolean {
        if (node == null || !node.refresh()) return false
        val metrics = resources.displayMetrics
        val maxArea = 0.35 * metrics.widthPixels * metrics.heightPixels
        val bounds = Rect()
        var candidate: AccessibilityNodeInfo? = node
        var depth = 0
        while (candidate != null && depth < 4) {
            candidate.getBoundsInScreen(bounds)
            if (bounds.width().toLong() * bounds.height() > maxArea) break   // never click a screen-sized container
            if (candidate.isClickable && candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            candidate = candidate.parent
            depth++
        }
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        return dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 45L)).build(),
            null, null
        )
    }

    private fun swipeNext() {
        if (!Controller.running) return
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val path = Path().apply {
            moveTo(x, metrics.heightPixels * 0.80f)
            lineTo(x, metrics.heightPixels * 0.22f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 125L)).build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { Controller.update("Next video — scanning") }
            override fun onCancelled(gestureDescription: GestureDescription?) { Controller.update("Scroll interrupted — retrying scan") }
        }, handler)
        if (!accepted) Controller.update("Scroll busy — waiting for next attempt")
    }

    fun dumpSoon() {
        Controller.update("Switch to TikTok — capturing visible controls in 6 seconds…")
        handler.postDelayed({
            val root = rootInActiveWindow
            val out = StringBuilder("package=" + root?.packageName + "\n")
            if (root != null) dumpTree(root, out, 0)
            Controller.dump = out.toString()
            Controller.update("Screen captured — return to ClearReposts")
        }, 6000L)
    }

    private fun dumpTree(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.isNotBlank() || desc.isNotBlank() || node.isClickable) {
            out.append("  ".repeat(minOf(depth, 7)))
                .append("[").append(node.className?.toString()?.substringAfterLast('.')).append("]")
                .append(if (node.isClickable) " clickable" else "")
                .append(" text=").append(text)
                .append(" desc=").append(desc)
                .append(" id=").append(node.viewIdResourceName)
                .append(" bounds=").append(Rect().also(node::getBoundsInScreen))
                .append('\n')
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { dumpTree(it, out, depth + 1) }
    }

    override fun onServiceConnected() {
        instance = this
        Controller.update("Accessibility service ready")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val m = machine
        if (event == null || m == null || !Controller.running) return
        evTotal.incrementAndGet()
        if (event.packageName?.toString()?.let { it in tiktok } != true) { evUnneeded.incrementAndGet(); return }
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val text = Text.normalize(event.text.joinToString(" "))
            if (text.isNotEmpty() && successNorm.any { text.contains(it) }) successAt = SystemClock.elapsedRealtime()
        }
        // Pure waiting (e.g. after a swipe) can't be shortened by an event.
        if (m.idleUntil > SystemClock.elapsedRealtime()) { evUnneeded.incrementAndGet(); return }
        if (pending.compareAndSet(false, true)) {         // debounce: at most one evaluation queued
            handler.removeCallbacks(evalRunnable)
            handler.postDelayed(evalRunnable, cfg.eventDebounce)
        } else evUnneeded.incrementAndGet()
    }

    override fun onInterrupt() { Controller.stop("Accessibility was interrupted") }

    override fun onDestroy() {
        halt()
        instance = null
        Controller.stop("Accessibility service turned off")
        thread.quitSafely()
        super.onDestroy()
    }

    private fun showOverlay() {
        if (overlay != null) return
        val density = resources.displayMetrics.density
        val pill = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding((18 * density).toInt(), (10 * density).toInt(), (18 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                setColor(0xEE6D4AFF.toInt())
                cornerRadius = 100 * density
            }
            setOnClickListener { Controller.stop("Cancelled by you. " + Controller.removed + " confirmed removed.") }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (48 * density).toInt() }
        getSystemService(WindowManager::class.java).addView(pill, params)
        overlay = pill
        refreshOverlay()
    }

    fun refreshOverlay() {
        main.post { overlay?.text = Controller.removed.toString() + " confirmed • " + Controller.skipped + " unverified  |  STOP" }
    }

    private fun hideOverlay() {
        overlay?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        overlay = null
    }
}
