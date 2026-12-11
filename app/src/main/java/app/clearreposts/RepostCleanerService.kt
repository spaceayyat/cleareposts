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

/** Fast, event-driven scanner. A dismissed menu alone is never proof of removal. */
class RepostCleanerService : AccessibilityService() {
    companion object { @Volatile var instance: RepostCleanerService? = null }
    private enum class Step { FIND_SHARE, FIND_REMOVE, VERIFY_ACTION, VERIFY_SHARE, VERIFY_RESULT, WAIT_NEXT }
    private enum class Target { SHARE, REMOVE }

    private val handler = Handler(Looper.getMainLooper())
    private val tiktok = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
    private val shareTerms = listOf("share", "share video", "send to", "partager", "compartir", "teilen", "condividi", "chia sẻ", "مشاركة", "分享", "共有")
    private val removeTerms = listOf("remove repost", "undo repost", "unrepost", "remove reposting", "supprimer le repost", "annuler le repost", "retirer le repost", "eliminar republicación", "quitar repost", "repost entfernen", "repost kaldır", "إزالة إعادة النشر", "إلغاء إعادة النشر", "إزالة إعادة نشر")
    private val repostTerms = listOf("repost", "repost video", "repost again", "repostear", "republicar", "reposter", "erneut posten", "إعادة النشر", "إعادة نشر")
    private val successTerms = listOf("you removed a repost", "repost removed", "removed repost", "you removed this repost", "repost was removed", "vous avez supprimé le repost", "repost supprimé", "eliminaste la republicación", "repost eliminado", "تمت إزالة إعادة النشر", "لقد أزلت إعادة النشر")
    private val chromeTerms = setOf("share", "like", "comment", "comments", "save", "favorite", "follow", "following", "for you", "home", "profile", "inbox", "discover", "مشاركة", "إعجاب", "تعليق", "حفظ", "متابعة", "الرئيسية", "الملف الشخصي")

    private val tick = object : Runnable {
        override fun run() {
            if (!Controller.running) return
            val delay = try { step() } catch (_: Exception) {
                Controller.update("Screen changed unexpectedly — recovering")
                250L
            }
            if (Controller.running) handler.postDelayed(this, delay.coerceAtLeast(25L))
        }
    }

    private var current = Step.FIND_SHARE
    private var since = 0L
    private var speed = Speed.TURBO
    private var removeLabels = emptyList<String>()
    private var shareLabels = emptyList<String>()
    private var overlay: TextView? = null
    private var beforeSwipeSignature: String? = null
    private var unchangedSwipes = 0
    private var retryCount = 0
    private var confirmationHandled = false
    private var lastPackage = ""

    fun kick() {
        speed = Prefs.speed(this)
        removeLabels = Prefs.get(this, "remove", Prefs.DEF_REMOVE)
        shareLabels = Prefs.get(this, "share", Prefs.DEF_SHARE)
        unchangedSwipes = 0
        retryCount = 0
        confirmationHandled = false
        beforeSwipeSignature = null
        lastPackage = ""
        handler.removeCallbacksAndMessages(null)
        go(Step.FIND_SHARE)
        showOverlay()
        Controller.update("Turbo scanner starting…")
        handler.postDelayed(tick, 350L)
    }

    fun halt() {
        handler.removeCallbacksAndMessages(null)
        hideOverlay()
    }

    private fun go(step: Step) { current = step; since = SystemClock.uptimeMillis() }
    private fun waited(): Long = SystemClock.uptimeMillis() - since

    private fun step(): Long {
        val root = rootInActiveWindow
        if (root == null || root.packageName?.toString()?.let { it in tiktok } != true) {
            if (Controller.status != "Waiting for TikTok…") Controller.update("Waiting for TikTok…")
            return 300L
        }
        val packageName = root.packageName?.toString().orEmpty()
        if (packageName != lastPackage) {
            lastPackage = packageName
            Controller.update("TikTok connected — turbo scanning")
        }
        val signature = contentSignature(root)
        if (current in setOf(Step.VERIFY_ACTION, Step.VERIFY_SHARE, Step.VERIFY_RESULT) && hasSuccessMessage(root)) {
            completeRemoval(signature)
            return speed.settle
        }

        return when (current) {
            Step.FIND_SHARE -> {
                val share = findTarget(root, shareLabels.ifEmpty { shareTerms }, Target.SHARE)
                if (share != null) {
                    retryCount = 0
                    confirmationHandled = false
                    if (clickNode(share)) {
                        go(Step.FIND_REMOVE)
                        Controller.update("Share opened — finding Remove repost")
                        speed.poll
                    } else skipAndAdvance(signature, "Share couldn't be activated")
                } else if (waited() > speed.shareTimeout) {
                    skipAndAdvance(signature, "Share control not found on this video")
                } else speed.poll
            }
            Step.FIND_REMOVE -> {
                val remove = findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE)
                if (remove != null) {
                    if (clickNode(remove)) {
                        go(Step.VERIFY_ACTION)
                        Controller.update("Removal tapped — verifying with TikTok")
                        speed.poll
                    } else if (waited() > 700L) finishUnverified(signature, "Remove repost couldn't be activated")
                    else speed.poll
                } else if (waited() > speed.menuTimeout) {
                    finishUnverified(signature, "Remove repost wasn't available")
                } else speed.poll
            }
            Step.VERIFY_ACTION -> {
                if (hasConfirmation(root)) {
                    if (!confirmationHandled) {
                        val confirm = findConfirmation(root)
                        if (confirm != null && clickNode(confirm)) {
                            confirmationHandled = true
                            go(Step.VERIFY_ACTION)
                            Controller.update("Confirmation accepted — checking result")
                            return speed.poll
                        }
                    }
                    if (waited() > speed.verifyTimeout) finishUnverified(signature, "Confirmation couldn't be completed")
                    else speed.poll
                } else {
                    val removeStillVisible = findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE) != null
                    if (removeStillVisible && waited() > speed.actionWait) {
                        if (retryCount == 0) {
                            retryCount++
                            findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE)?.let(::clickNode)
                            go(Step.VERIFY_ACTION)
                            Controller.update("Action still visible — retrying once")
                            speed.poll
                        } else finishUnverified(signature, "TikTok still shows Remove repost")
                    } else if (!removeStillVisible && waited() > speed.actionWait) {
                        go(Step.VERIFY_SHARE)
                        Controller.update("Checking the repost state")
                        speed.poll
                    } else speed.poll
                }
            }
            Step.VERIFY_SHARE -> {
                val share = findTarget(root, shareLabels.ifEmpty { shareTerms }, Target.SHARE)
                if (share != null && waited() > 120L) {
                    if (clickNode(share)) {
                        go(Step.VERIFY_RESULT)
                        Controller.update("Reopening Share to confirm removal")
                        speed.poll
                    } else if (waited() > speed.verifyTimeout) finishUnverified(signature, "Couldn't verify the repost state")
                    else speed.poll
                } else if (waited() > speed.verifyTimeout) finishUnverified(signature, "Couldn't reopen Share to verify")
                else speed.poll
            }
            Step.VERIFY_RESULT -> {
                val removeStillVisible = findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE) != null
                val repostVisible = findRepostAction(root)
                when {
                    removeStillVisible && retryCount == 0 -> {
                        retryCount++
                        findTarget(root, removeLabels.ifEmpty { removeTerms }, Target.REMOVE)?.let(::clickNode)
                        go(Step.VERIFY_ACTION)
                        Controller.update("Repost is still active — retrying removal")
                        speed.poll
                    }
                    removeStillVisible -> finishUnverified(signature, "TikTok still lists this as reposted")
                    repostVisible -> completeRemoval(signature)
                    waited() > speed.verifyTimeout -> finishUnverified(signature, "TikTok didn't expose a clear verification result")
                    else -> speed.poll
                }
            }
            Step.WAIT_NEXT -> {
                if (waited() < speed.settle) return speed.poll
                val previous = beforeSwipeSignature
                if (previous != null && signature != null && previous == signature) {
                    unchangedSwipes++
                    Controller.update("Checking list end ($unchangedSwipes/3 unchanged swipes)")
                    if (unchangedSwipes >= 3) {
                        Controller.stop("Reached the apparent end. " + Controller.removed + " confirmed removed; " + Controller.skipped + " unverified.")
                        return 0L
                    }
                } else if (signature != null && signature != previous) unchangedSwipes = 0
                go(Step.FIND_SHARE)
                speed.poll
            }
        }
    }

    private fun completeRemoval(signature: String?): Long {
        Controller.removed++
        Controller.processed++
        retryCount = 0
        Controller.update("Removal confirmed — moving to the next repost")
        scheduleNext(signature)
        return speed.settle
    }

    private fun finishUnverified(signature: String?, reason: String): Long {
        if (current == Step.FIND_REMOVE || current == Step.VERIFY_ACTION || current == Step.VERIFY_RESULT) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        Controller.skipped++
        Controller.processed++
        retryCount = 0
        Controller.update("$reason — not counted as removed")
        scheduleNext(signature)
        return speed.settle
    }

    private fun skipAndAdvance(signature: String?, reason: String): Long {
        finishUnverified(signature, reason)
        return speed.settle
    }

    private fun scheduleNext(signature: String?) {
        beforeSwipeSignature = signature
        go(Step.WAIT_NEXT)
        handler.postDelayed({ swipeNext() }, 120L)
    }

    private fun findTarget(root: AccessibilityNodeInfo, customLabels: List<String>, target: Target): AccessibilityNodeInfo? {
        val labels = (customLabels + if (target == Target.SHARE) shareTerms else removeTerms)
            .map(::normalize).filter { it.isNotBlank() }.distinct()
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
                    Target.REMOVE -> id.contains("remove_repost") ||
                        (id.contains("repost") && (id.contains("remove") || id.contains("undo")))
                }
                if (labelMatch || idMatch) return node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun findRepostAction(root: AccessibilityNodeInfo): Boolean {
        val terms = repostTerms.map(::normalize)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val text = normalize(node.text?.toString().orEmpty())
                val desc = normalize(node.contentDescription?.toString().orEmpty())
                val id = normalize(node.viewIdResourceName.orEmpty())
                val isRemove = removeTerms.any { text.contains(normalize(it)) || desc.contains(normalize(it)) }
                if (!isRemove && (text in terms || desc in terms ||
                        (id.contains("repost") && !id.contains("remove") && !id.contains("undo")))) return true
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return false
    }

    private fun hasSuccessMessage(root: AccessibilityNodeInfo): Boolean {
        val all = collectText(root).map(::normalize)
        return all.any { value -> successTerms.any { value.contains(normalize(it)) } }
    }

    private fun hasConfirmation(root: AccessibilityNodeInfo): Boolean {
        val all = collectText(root).joinToString(" ").lowercase(Locale.ROOT)
        return all.contains("are you sure") || all.contains("confirm removal") ||
            all.contains("remove repost?") || all.contains("confirm repost removal")
    }

    private fun findConfirmation(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val terms = setOf("confirm", "yes", "remove", "supprimer", "إزالة", "حذف")
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isClickable) {
                val text = normalize(node.text?.toString().orEmpty())
                val desc = normalize(node.contentDescription?.toString().orEmpty())
                if (text in terms || desc in terms) return node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[\\\\p{Punct}\\\\s]+"), " ").trim()

    private fun contentSignature(root: AccessibilityNodeInfo): String? {
        val values = collectText(root).map(::normalize).filter { value ->
            value.length >= 4 && value !in chromeTerms &&
                !value.matches(Regex("[0-9., ]+")) &&
                !shareTerms.any { normalize(it) == value } &&
                !removeTerms.any { normalize(it) == value }
        }.distinct().take(20)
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
        var candidate: AccessibilityNodeInfo? = node
        var depth = 0
        while (candidate != null && depth < 6) {
            if (candidate.isClickable && candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            candidate = candidate.parent
            depth++
        }
        val bounds = Rect()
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
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Controller.update("Next video — scanning")
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                Controller.update("Scroll interrupted — retrying scan")
            }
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
        if (event?.packageName?.toString()?.let { it in tiktok } == true && Controller.running) {
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, speed.eventDebounce)
        }
    }

    override fun onInterrupt() { Controller.stop("Accessibility was interrupted") }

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
        overlay?.text = Controller.removed.toString() + " confirmed • " + Controller.skipped + " unverified  |  STOP"
    }

    private fun hideOverlay() {
        overlay?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        overlay = null
    }
}
