package app.clearreposts

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * Turns an accessibility tree into an Observation with as little tree traversal as possible:
 *  1. a cached view-id (an id string only; node references are never kept between scans) re-validated by label,
 *  2. the system's targeted findAccessibilityNodeInfosByText per label,
 *  3. the old breadth-first scan (labels + id heuristics) as a rate-limited fallback.
 * Only the queries the current state asks for (wants) are run.
 */
class Detector(
    private val share: LabelSet,
    private val remove: LabelSet,
    private val repost: LabelSet,
    private val confirmPhrases: List<String>,
    private val confirmButtons: Set<String>,
    private val chromeTerms: Set<String>,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() }
) {
    companion object {
        private const val FALLBACK_MS = 350L
        private val numeric = Regex("[0-9 ]+")
    }

    private var shareId: String? = null
    private var removeId: String? = null
    private var lastShareFallback = 0L
    private var lastRemoveFallback = 0L
    private val excluded: Set<String> = (share.terms + remove.terms).toSet()

    /** Valid only for the action taken right after the observe() that produced them. */
    var shareNode: AccessibilityNodeInfo? = null; private set
    var removeNode: AccessibilityNodeInfo? = null; private set
    var confirmNode: AccessibilityNodeInfo? = null; private set
    var lastWindowId = -1; private set

    fun clearCache() { shareId = null; removeId = null }

    fun observe(root: AccessibilityNodeInfo, wants: Int, videoWindowId: Int, toast: Boolean): Observation {
        shareNode = null; removeNode = null; confirmNode = null
        lastWindowId = root.windowId
        val other = videoWindowId != -1 && root.windowId != videoWindowId
        var shareFound = false
        var removeFound = false
        val removeFirst = wants and W_REMOVE_FIRST != 0

        if (removeFirst && wants and W_REMOVE != 0) { removeNode = find(root, true); removeFound = removeNode != null }
        if (!removeFound && wants and W_SHARE != 0 && !other) { shareNode = find(root, false); shareFound = shareNode != null }
        if (!removeFirst && !shareFound && wants and W_REMOVE != 0) { removeNode = find(root, true); removeFound = removeNode != null }

        var dialog = false
        var button = false
        if (wants and W_CONFIRM != 0 && !removeFound) {
            dialog = hasConfirmation(root)
            if (dialog) { confirmNode = findConfirmButton(root); button = confirmNode != null }
        }
        val repostSeen = wants and W_REPOST != 0 && other && !removeFound && hasRepostAction(root)
        val sig = if (wants and W_SIGNATURE != 0) signature(root) else null
        return Observation(shareFound, removeFound, dialog, button, repostSeen, other, toast, sig)
    }

    private fun labelMatch(n: AccessibilityNodeInfo, set: LabelSet) = set.matches(n.text, n.contentDescription)

    private fun idHeuristic(id: String?, isRemove: Boolean): Boolean {
        val v = Text.normalize(id).replace(' ', '_')
        if (v.isEmpty()) return false
        val raw = (id ?: "").lowercase()
        return if (isRemove) raw.contains("remove_repost") || (raw.contains("repost") && (raw.contains("remove") || raw.contains("undo")))
        else raw.contains("share")
    }

    private fun accept(n: AccessibilityNodeInfo, isRemove: Boolean) =
        n.isVisibleToUser && (labelMatch(n, if (isRemove) remove else share) || idHeuristic(n.viewIdResourceName, isRemove))

    private fun remember(isRemove: Boolean, id: String?) { if (isRemove) removeId = id else shareId = id }

    private fun find(root: AccessibilityNodeInfo, isRemove: Boolean): AccessibilityNodeInfo? {
        val set = if (isRemove) remove else share
        val cached = if (isRemove) removeId else shareId
        if (cached != null) {
            root.findAccessibilityNodeInfosByViewId(cached)?.let { l -> for (n in l) if (accept(n, isRemove)) return n }
            remember(isRemove, null) // stale cache entry: evict, never reuse
        }
        for (term in set.terms) {
            val hits = root.findAccessibilityNodeInfosByText(term) ?: continue
            for (n in hits) if (n.isVisibleToUser && labelMatch(n, set)) { remember(isRemove, n.viewIdResourceName); return n }
        }
        val t = clock()
        val last = if (isRemove) lastRemoveFallback else lastShareFallback
        if (t - last < FALLBACK_MS) return null
        if (isRemove) lastRemoveFallback = t else lastShareFallback = t
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty()) {
            val n = q.removeFirst()
            if (accept(n, isRemove)) { remember(isRemove, n.viewIdResourceName); return n }
            for (i in 0 until n.childCount) n.getChild(i)?.let(q::add)
        }
        return null
    }

    private fun hasConfirmation(root: AccessibilityNodeInfo): Boolean {
        for (p in confirmPhrases) {
            val l = root.findAccessibilityNodeInfosByText(p) ?: continue
            if (l.any { it.isVisibleToUser }) return true
        }
        return false
    }

    private fun findConfirmButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty()) {
            val n = q.removeFirst()
            if (n.isVisibleToUser && n.isClickable &&
                (Text.normalize(n.text) in confirmButtons || Text.normalize(n.contentDescription) in confirmButtons)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let(q::add)
        }
        return null
    }

    /** The normal "Repost" action (never "Remove repost": labels are matched exactly). */
    private fun hasRepostAction(root: AccessibilityNodeInfo): Boolean {
        for (term in repost.terms) {
            val hits = root.findAccessibilityNodeInfosByText(term) ?: continue
            for (n in hits) if (n.isVisibleToUser && repost.matches(n.text, n.contentDescription) && !remove.matches(n.text, n.contentDescription)) return true
        }
        return false
    }

    /** Identifies the current video; stops after 20 distinct texts instead of reading the whole tree. */
    private fun signature(root: AccessibilityNodeInfo): String? {
        val seen = LinkedHashSet<String>()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty() && seen.size < 20) {
            val n = q.removeFirst()
            if (n.isVisibleToUser) { addSig(n.text, seen); addSig(n.contentDescription, seen) }
            for (i in 0 until n.childCount) n.getChild(i)?.let(q::add)
        }
        return seen.takeIf { it.isNotEmpty() }?.joinToString("|")
    }

    private fun addSig(cs: CharSequence?, seen: MutableSet<String>) {
        val v = Text.normalize(cs)
        if (v.length >= 4 && v !in chromeTerms && v !in excluded && !numeric.matches(v)) seen.add(v)
    }
}
