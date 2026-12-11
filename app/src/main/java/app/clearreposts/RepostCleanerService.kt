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
import java.util.ArrayDeque
import java.util.Locale

/**
 * Accessibility-driven repost cleaner.
 *
 * The user opens Profile > Reposts > a repost video. From there the service:
 * 1. locates Share from the accessibility tree (labels, descriptions, or view IDs),
 * 2. opens the share sheet and locates the remove-repost action,
 * 3. verifies that the action disappeared / the screen changed,
 * 4. advances to the next repost and repeats.
 *
 * It does not use a fixed "N misses means done" rule. End-of-list detection is
 * conservative: it only stops after repeated unchanged swipes when TikTok exposes
 * meaningful, stable content text. If the UI exposes no unique content, it keeps
 * scanning until the user stops it rather than guessing that the list is finished.
 */
class RepostCleanerService : AccessibilityService() {

    companion object {
        @Volatile var instance: RepostCleanerService? = null
    }

    private enum class Step { FIND_SHARE, FIND_REMOVE, VERIFY_REMOVE, WAIT_NEXT }

    private val handler = Handler(Looper.getMainLooper())
    private val tiktok = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")

    private val shareTerms = listOf(
        "share", "share video", "send to", "partager", "compartir", "teilen",
        "condividi", "chia sẻ", "مشاركة", "分享", "共有"
    )
    private val removeTerms = listOf(
        "remove repost", "undo repost", "unrepost", "remove reposting",
        "supprimer le repost", "annuler le repost", "retirer le repost",
        "eliminar republicación", "quitar repost", "repost entfernen",
        "repost kaldır", "إزالة إعادة النشر", "إلغاء إعادة النشر", "إزالة إعادة نشر"
    )
    private val confirmationTerms = listOf("confirm", "yes", "remove", "supprimer", "إزالة", "حذف")
    private val chromeTerms = setOf(
        "share", "like", "comment", "comments", "save", "favorite", "follow",
        "following", "for you", "home", "profile", "inbox", "discover",
        "مشاركة", "إعجاب", "تعليق", "حفظ", "متابعة", "الرئيسية", "الملف الشخصي"
    )

    private val tick = object : Runnable {
        override fun run() {
            if (!Controller.running) return
            val delay = try {
                step()
            } catch (e: Exception) {
                Controller.update("Temporary screen-reading error; retrying")
                700L
            }
            if (Controller.running) handler.postDelayed(this, delay.coerceAtLeast(40L))
        }
    }

    private var current = Step.FIND_SHARE
    private var since = 0L
    private var speed = Speed.FAST
    private var removeLabels = emptyList<String>()
    private var shareLabels = emptyList<String>()
    private var overlay: TextView? = null
    private var beforeSwipeSignature: String? = null
    private var beforeRemoveSignature: String? = null
    private var unchangedSwipes = 0
    private var confirmationRetried = false
    private var removeRetry = false
    private var lastPackage = ""

    fun kick() {
        speed = Prefs.speed(this)
        removeLabels = Prefs.get(this, "remove", Prefs.DEF_REMOVE)
        shareLabels = Prefs.get(this, "share", Prefs.DEF_SHARE)
        unchangedSwipes = 0
        confirmationRetried = false
        removeRetry = false
        beforeSwipeSignature = null
        handler.removeCallbacksAndMessages(null)
        go(Step.FIND_SHARE)
        showOverlay()
        Controller.update("Opening TikTok scanner…")
        handler.postDelayed(tick, 1200L)
    }

    fun halt() {
        handler.removeCallbacksAndMessages(null)
        hideOverlay()
    }

    private fun go(step: Step) {
        current = step
        since = SystemClock.uptimeMillis()
    }

    private fun waited(): Long = SystemClock.uptimeMillis() - since

    private fun step(): Long {
        val root = rootInActiveWindow
        if (root == null || root.packageName?.toString()?.let { it in tiktok } != true) {
            if (Controller.status != "Waiting for TikTok…") Controller.update("Waiting for TikTok…")
            return 600L
        }

        val packageName = root.packageName?.toString().orEmpty()
        if (packageName != lastPackage) {
            lastPackage = packageName
            Controller.update("TikTok connected — scanning")
        }

        val signature = contentSignature(root)
        return when (current) {
            Step.FIND_SHARE -> {
                val share = findTarget(root, shareLabels.ifEmpty { shareTerms }, Target.SHARE)
                if (share != null) {
                    beforeRemoveSignature = signature
                    if (clickNode(share)) {
                        confirmationRetried = false
                        removeRetry = false
                        go(Step.FIND_REMOVE)
                        Controller.update("Share menu opened — locating Remove repost")
                        speed.poll
                    } else {
                        skipAndAdvance(signature, "Couldn't activate Share")
                    }
                } else if (waited() > 2600L) {
                    skipAndAdvance(signature, "No Share action on this video")
                } else speed.poll
            }

            Step.FIND_REMOVE -> {
                val remove = findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE)
                if (remove != null) {
                    if (clickNode(remove)) {
                        go(Step.VERIFY_REMOVE)
                        Controller.update("Remove repost tapped — verifying")
                        350L
                    } else {
                        if (!removeRetry) {
                            removeRetry = true
                            500L
                        } else {
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            skipAndAdvance(signature, "Couldn't activate Remove repost")
                        }
                    }
                } else if (waited() > 2400L) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    skipAndAdvance(signature, "Remove repost wasn't found — continuing")
                } else speed.poll
            }

            Step.VERIFY_REMOVE -> {
                val dialogText = collectText(root).joinToString(" ").lowercase(Locale.ROOT)
                val looksLikeConfirmation = dialogText.contains("are you sure") ||
                    dialogText.contains("confirm removal") ||
                    dialogText.contains("remove repost?")
                if (looksLikeConfirmation && !confirmationRetried) {
                    val confirm = findConfirmation(root)
                    if (confirm != null && clickNode(confirm)) {
                        confirmationRetried = true
                        since = SystemClock.uptimeMillis()
                        Controller.update("Confirming removal…")
                        return 400L
                    }
                }

                val removeStillVisible = findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE) != null
                val changed = signature != null && signature != beforeRemoveSignature
                if (!removeStillVisible && (changed || waited() > 900L)) {
                    Controller.removed++
                    Controller.processed++
                    Controller.update("Removed repost — moving to the next one")
                    removeRetry = false
                    scheduleNext(signature)
                    speed.settle
                } else if (waited() > 5200L) {
                    if (!removeRetry && removeStillVisible) {
                        removeRetry = true
                        val retry = findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE)
                        if (retry != null) clickNode(retry)
                        since = SystemClock.uptimeMillis()
                        Controller.update("Retrying an unconfirmed removal…")
                        500L
                    } else {
                        Controller.skipped++
                        Controller.processed++
                        Controller.update("Removal couldn't be verified — continuing carefully")
                        scheduleNext(signature)
                        speed.settle
                    }
                } else speed.poll
            }

            Step.WAIT_NEXT -> {
                if (waited() < speed.settle) return speed.poll
                val previous = beforeSwipeSignature
                if (previous != null && signature != null && previous == signature) {
                    unchangedSwipes++
                    Controller.update("Checking end of repost list ($unchangedSwipes/3)")
                    if (unchangedSwipes >= 3) {
                        Controller.stop("Reached the apparent end of the repost list. Removed ${Controller.removed}; skipped ${Controller.skipped}.")
                        return 0L
                    }
                } else if (signature != null && signature != previous) {
                    unchangedSwipes = 0
                }
                // When TikTok exposes no unique content text, do not guess that
                // the list ended: continue until the user cancels.
                go(Step.FIND_SHARE)
                speed.poll
            }
        }
    }

    private enum class Target { SHARE, REMOVE }

    private fun findTarget(root: AccessibilityNodeInfo, customLabels: List<String>, target: Target): AccessibilityNodeInfo? {
        val labels = (customLabels + if (target == Target.SHARE) shareTerms else removeTerms)
            .map { normalize(it) }.filter { it.isNotBlank() }.distinct()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val text = normalize(node.text?.toString().orEmpty())
                val desc = normalize(node.contentDescription?.toString().orEmpty())
                val id = normalize(node.viewIdResourceName.orEmpty())
                val labelMatch = labels.any { term ->
                    text == term || desc == term || desc.startsWith("$term ") ||
                        (target == Target.REMOVE && (text.contains(term) || desc.contains(term)))
                }
                val idMatch = when (target) {
                    Target.SHARE -> id.contains("share")
                    Target.REMOVE -> (id.contains("repost") && (id.contains("remove") || id.contains("undo"))) ||
                        id.contains("remove_repost")
                }
                if (labelMatch || idMatch) return node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun findConfirmation(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isClickable) {
                val text = normalize(node.text?.toString().orEmpty())
                val desc = normalize(node.contentDescription?.toString().orEmpty())
                if ((text in confirmationTerms || desc in confirmationTerms) &&
                    (text != "yes" && desc != "yes" || collectText(root).any { it.contains("remove repost", true) })
                ) return node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[\\p{Punct}\\s]+"), " ").trim()

    private fun contentSignature(root: AccessibilityNodeInfo): String? {
        val values = collectText(root)
            .map { normalize(it) }
            .filter { it.length >= 4 && it !in chromeTerms && !it.matches(Regex("[0-9., ]+")) }
            .distinct()
            .take(24)
        return values.takeIf { it.isNotEmpty() }?.joinToString("|")
    }

    private fun collectText(root: AccessibilityNodeInfo): List<String> {
        val out = mutableListOf<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                node.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
                node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return out
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var currentNode: AccessibilityNodeInfo? = node
        var hops = 0
        while (currentNode != null && hops < 5) {
            if (currentNode.isClickable && currentNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            currentNode = currentNode.parent
            hops++
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        return dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 60L)).build(),
            null,
            null
        )
    }

    private fun skipAndAdvance(signature: String?, reason: String): Long {
        Controller.skipped++
        Controller.processed++
        Controller.update("$reason — checking the next video")
        scheduleNext(signature)
        return 250L + speed.settle
    }

    private fun scheduleNext(signature: String?) {
        beforeSwipeSignature = signature
        go(Step.WAIT_NEXT)
        handler.postDelayed({ swipeNext() }, 250L)
    }

    private fun swipeNext() {
        if (!Controller.running) return
        val display = resources.displayMetrics
        val x = display.widthPixels / 2f
        val path = Path().apply {
            moveTo(x, display.heightPixels * 0.78f)
            lineTo(x, display.heightPixels * 0.24f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 150L))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Controller.update("Scrolled — checking the next repost")
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                Controller.update("Scroll was interrupted — retrying")
            }
        }, handler)
        if (!accepted) Controller.update("Scroll unavailable — retrying")
    }

    fun dumpSoon() {
        Controller.update("Switch to TikTok — capturing its visible controls in 6 seconds…")
        handler.postDelayed({
            val root = rootInActiveWindow
            val sb = StringBuilder("package=${root?.packageName}\n")
            if (root != null) dumpTree(root, sb, 0)
            Controller.dump = sb.toString()
            Controller.update("Screen captured — return to ClearReposts")
        }, 6000L)
    }

    private fun dumpTree(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (text.isNotBlank() || desc.isNotBlank() || node.isClickable) {
            out.append("  ".repeat(minOf(depth, 7)))
                .append("[${node.className?.toString()?.substringAfterLast('.')}]")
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
        // Accessibility events are used as a wake-up signal by Android; the
        // bounded polling loop still handles apps that emit sparse events.
        if (event?.packageName?.toString()?.let { it in tiktok } == true && Controller.running &&
            current == Step.FIND_SHARE && waited() > 500L
        ) {
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    override fun onInterrupt() {
        Controller.stop("Accessibility was interrupted")
    }

    override fun onDestroy() {
        halt()
        instance = null
        Controller.stop("Accessibility service turned off")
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
            setOnClickListener { Controller.stop("Cancelled by user. Removed ${Controller.removed}.") }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (48 * density).toInt()
        }
        getSystemService(WindowManager::class.java).addView(pill, params)
        overlay = pill
        refreshOverlay()
    }

    fun refreshOverlay() {
        overlay?.text = "${Controller.removed} removed • ${Controller.skipped} skipped  |  STOP"
    }

    private fun hideOverlay() {
        overlay?.let {
            runCatching { getSystemService(WindowManager::class.java).removeView(it) }
        }
        overlay = null
    }
}
