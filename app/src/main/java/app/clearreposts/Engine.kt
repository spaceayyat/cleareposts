package app.clearreposts

import java.util.Locale

// Pure Kotlin (no Android types) so all decision logic is unit-testable on the JVM.

object Text {
    // NB: the previous implementation used "[\\\\p{Punct}\\\\s]+", which is a class of the literal letters p,u,n,c,t,s.
    private val separators = Regex("[\\p{Punct}\\s]+")
    fun normalize(value: CharSequence?): String =
        if (value == null) "" else separators.replace(value.toString().lowercase(Locale.ROOT), " ").trim()
}

/** Pre-normalised label list. Exact match on text, or on content-description (optionally followed by more words). */
class LabelSet(raw: List<String>) {
    val terms: List<String> = raw.map { Text.normalize(it) }.filter { it.isNotEmpty() }.distinct()
    fun matches(text: CharSequence?, desc: CharSequence?): Boolean {
        val t = Text.normalize(text)
        val d = Text.normalize(desc)
        for (term in terms) {
            if (t.isNotEmpty() && t == term) return true
            if (d.isNotEmpty() && (d == term || d.startsWith("$term "))) return true
        }
        return false
    }
}

const val W_SHARE = 1
const val W_REMOVE = 2
const val W_CONFIRM = 4
const val W_REPOST = 8
const val W_SIGNATURE = 16
const val W_REMOVE_FIRST = 32   // look for Remove before Share (menu may already be open)

data class Observation(
    val share: Boolean = false,
    val remove: Boolean = false,
    val confirmDialog: Boolean = false,
    val confirmButton: Boolean = false,
    val repost: Boolean = false,        // the normal "Repost" action, seen inside an open menu
    val otherWindow: Boolean = false,   // a different window than the video is in front (share sheet / dialog)
    val toast: Boolean = false,         // a "repost removed" toast arrived after our last tap
    val signature: String? = null
)

sealed class Action {
    object None : Action()
    object ClickShare : Action()
    object ClickRemove : Action()
    object ClickConfirm : Action()
    object Back : Action()
    object Swipe : Action()
    data class Stop(val reason: String) : Action()
}

data class EngineConfig(
    val poll: Long, val shareTimeout: Long, val menuTimeout: Long, val actionWait: Long,
    val verifyTimeout: Long, val settle: Long, val eventDebounce: Long,
    val swipeDelay: Long = 180,
    val sheetSettle: Long = 120,      // "not reposted" evidence must hold this long
    val openGrace: Long = 300,        // after tapping Share, don't call the menu "closed" before this
    val closeTimeout: Long = 700,
    val confirmSettle: Long = 220,
    val backSettle: Long = 120,
    val maxRetries: Int = 2,
    val maxConsecutiveSkips: Int = 12,
    val unchangedLimit: Int = 3,
    val endAfterNudges: Int = 3
) {
    companion object {
        fun of(s: Speed) = EngineConfig(s.poll, s.shareTimeout, s.menuTimeout, s.actionWait, s.verifyTimeout, s.settle, s.eventDebounce)
    }
}

class Stats {
    var startedAt = 0L
    var endedAt = 0L
    var videos = 0
    var removed = 0
    var notReposted = 0
    var skipped = 0
    var failures = 0
    var recoveries = 0
    var staleActions = 0
    var menuClosed = 0
    var eventsTotal = 0L
    var eventsUnneeded = 0L
    private var detectNs = 0L
    private var detectN = 0L
    private var locateMs = 0L
    private var locateN = 0
    private var videoMs = 0L

    fun addDetect(ns: Long) { detectNs += ns; detectN++ }
    fun addLocate(ms: Long) { locateMs += ms; locateN++ }
    fun addVideo(ms: Long) { videoMs += ms; videos++ }
    fun avgDetectMs() = if (detectN == 0L) 0.0 else detectNs / detectN / 1_000_000.0
    fun avgLocateMs() = if (locateN == 0) 0L else locateMs / locateN
    fun avgVideoMs() = if (videos == 0) 0L else videoMs / videos

    fun summary(nowMs: Long): String {
        val end = if (endedAt > 0) endedAt else nowMs
        return "videos $videos · removed $removed · not reposted $notReposted · skipped $skipped · recoveries $recoveries\n" +
            "scan ${"%.1f".format(Locale.ROOT, avgDetectMs())} ms avg · found Remove ${avgLocateMs()} ms after Share · ${avgVideoMs()} ms/video\n" +
            "events $eventsTotal (unneeded $eventsUnneeded) · stale taps $staleActions · menu closed early $menuClosed · ${(end - startedAt) / 1000} s"
    }
}

/**
 * Per-video flow: FIND_SHARE -> FIND_REMOVE -> APPLY_REMOVE -> (CLOSING) -> WAIT_NEXT -> FIND_SHARE ...
 * It never swipes while a video is unresolved; every retry happens on the same video.
 */
class ScanMachine(val cfg: EngineConfig, private val now: () -> Long) {
    enum class State { FIND_SHARE, FIND_REMOVE, APPLY_REMOVE, CLOSING, WAIT_NEXT, DONE }
    private enum class Next { ADVANCE, RETRY }
    private enum class Last { NONE, SHARE, REMOVE, CONFIRM }

    @Volatile var state = State.WAIT_NEXT; private set
    /** Events are pointless before this time (pure waiting). */
    @Volatile var idleUntil = 0L; private set
    var message = "Starting…"; private set
    var removed = 0; private set
    var processed = 0; private set
    var skipped = 0; private set
    var notReposted = 0; private set
    var videoIndex = 1; private set
    val stats = Stats()

    private var since = now()
    private var findShareSince = 0L
    private var findRemoveSince = 0L
    private var videoStartedAt = since
    private var retryCount = 0
    private var removeTries = 0
    private var closeTries = 0
    private var confirmHandled = false
    private var sheetSince = -1L
    private var shareClickedAt = 0L
    private var consecutiveSkips = 0
    private var unchanged = 0
    private var nudges = 0
    private var prevSignature: String? = null
    private var next = Next.ADVANCE
    private var last = Last.NONE

    init { stats.startedAt = since; since = since - cfg.settle } // first video: no settle wait

    private fun waited() = now() - since
    private fun say(s: String) { message = s }

    fun wants(): Int = when (state) {
        State.FIND_SHARE -> W_SHARE or W_REMOVE
        State.FIND_REMOVE -> W_REMOVE or W_REPOST or W_SHARE or W_REMOVE_FIRST
        State.APPLY_REMOVE -> W_REMOVE or W_CONFIRM or W_REPOST or W_REMOVE_FIRST
        State.WAIT_NEXT -> if (waited() >= cfg.settle) W_SIGNATURE else 0
        else -> 0
    }

    /** TikTok isn't in front: don't let the "Share not found" clock run. */
    fun onNotInTikTok() { if (state == State.FIND_SHARE) since = now() }

    /** A tap could not be performed (stale node, not clickable). Roll back so the next observation re-decides. */
    fun onActionFailed() {
        stats.staleActions++
        when (last) {
            Last.SHARE -> { state = State.FIND_SHARE; since = findShareSince }
            Last.REMOVE -> {
                if (removeTries > 1) { removeTries--; since = now() - cfg.actionWait }
                else { removeTries = 0; state = State.FIND_REMOVE; since = findRemoveSince }
            }
            Last.CONFIRM -> confirmHandled = false
            Last.NONE -> {}
        }
        last = Last.NONE
    }

    fun onObservation(o: Observation): Action = when (state) {
        State.FIND_SHARE -> findShare(o)
        State.FIND_REMOVE -> findRemove(o)
        State.APPLY_REMOVE -> applyRemove(o)
        State.CLOSING -> closing(o)
        State.WAIT_NEXT -> waitNext(o)
        State.DONE -> Action.None
    }

    private fun enter(s: State) {
        state = s; since = now(); idleUntil = 0
        if (s == State.FIND_SHARE) findShareSince = since
        if (s == State.FIND_REMOVE) findRemoveSince = since
    }

    private fun findShare(o: Observation): Action = when {
        o.share -> {
            last = Last.SHARE; shareClickedAt = now(); sheetSince = -1
            enter(State.FIND_REMOVE); say("Share opened"); Action.ClickShare
        }
        o.remove -> { stats.recoveries++; beginRemove() }               // menu is already open
        o.otherWindow && waited() > cfg.sheetSettle -> fail("Another window is open", true)
        waited() > cfg.shareTimeout -> fail("Share control not found", false)  // never Back here: that would leave the viewer
        else -> Action.None
    }

    private fun beginRemove(): Action {
        last = Last.REMOVE; removeTries = 1; confirmHandled = false
        enter(State.APPLY_REMOVE); say("Remove repost tapped")
        return Action.ClickRemove
    }

    private fun findRemove(o: Observation): Action = when {
        o.remove -> { stats.addLocate(now() - shareClickedAt); beginRemove() }
        o.otherWindow -> {
            // Menu is open and Remove is absent. Only call it "not reposted" with positive evidence
            // (the normal Repost action is showing); otherwise keep waiting until the menu timeout.
            if (o.repost) { if (sheetSince < 0) sheetSince = now() } else sheetSince = -1
            when {
                sheetSince >= 0 && now() - sheetSince >= cfg.sheetSettle -> notRepostedVideo()
                waited() > cfg.menuTimeout -> fail("Remove repost wasn't found", true)
                else -> Action.None
            }
        }
        else -> {
            sheetSince = -1
            when {
                o.share && waited() >= cfg.openGrace -> { stats.menuClosed++; fail("Menu closed unexpectedly", false) }
                waited() > cfg.menuTimeout -> fail("Remove repost wasn't found", false)
                else -> Action.None
            }
        }
    }

    private fun applyRemove(o: Observation): Action {
        val w = waited()
        if (o.confirmDialog) {
            if (!confirmHandled) {
                if (o.confirmButton) {
                    confirmHandled = true; last = Last.CONFIRM; since = now(); say("Confirming removal")
                    return Action.ClickConfirm
                }
                return if (w > cfg.verifyTimeout) fail("Couldn't activate the confirmation", true) else Action.None
            }
            return if (w >= cfg.confirmSettle) complete(o.otherWindow) else Action.None
        }
        if (o.toast) return complete(o.otherWindow)                      // strongest evidence
        if (o.remove) {                                                  // still there: the tap didn't take
            if (w < cfg.actionWait) return Action.None
            if (removeTries <= cfg.maxRetries) {
                removeTries++; stats.recoveries++; last = Last.REMOVE; since = now()
                say("Remove repost still showing — tapping again")
                return Action.ClickRemove
            }
            return fail("Remove repost didn't take effect", true)
        }
        // Remove is gone, so the tap took effect.
        if (!o.otherWindow) return complete(false)                       // menu closed itself
        return if (o.repost || w >= cfg.actionWait) complete(true) else Action.None
    }

    private fun closing(o: Observation): Action {
        val w = waited()
        if (!o.otherWindow && w >= cfg.backSettle) return afterClose()
        if (w >= cfg.closeTimeout) {
            if (closeTries <= cfg.maxRetries) { closeTries++; stats.recoveries++; since = now(); return Action.Back }
            return afterClose()
        }
        return Action.None
    }

    private fun afterClose(): Action =
        if (next == Next.ADVANCE) advance() else { enter(State.FIND_SHARE); Action.None }

    private fun waitNext(o: Observation): Action {
        if (waited() < cfg.settle) return Action.None
        val sig = o.signature
        if (prevSignature != null && sig != null && sig == prevSignature) {
            unchanged++
            if (unchanged >= cfg.unchangedLimit) {
                nudges++
                if (nudges >= cfg.endAfterNudges) return stop("Reached the end of your reposts")
                unchanged = 0; say("Feed hasn't changed — nudging to next video")
                since = now(); idleUntil = since + cfg.settle
                return Action.Swipe
            }
            say("Waiting for the next video ($unchanged/${cfg.unchangedLimit})")
            since = now(); idleUntil = since + cfg.settle
            return Action.None
        }
        unchanged = 0; nudges = 0; prevSignature = sig
        videoStartedAt = now(); retryCount = 0; removeTries = 0; closeTries = 0; confirmHandled = false; sheetSince = -1
        enter(State.FIND_SHARE); say("Scanning video $videoIndex")
        return Action.None
    }

    private fun complete(back: Boolean): Action {
        removed++; processed++; consecutiveSkips = 0; retryCount = 0
        stats.removed++; stats.addVideo(now() - videoStartedAt)
        say("Removed $removed — next video")
        return if (back) closeThen(Next.ADVANCE) else advance()
    }

    private fun notRepostedVideo(): Action {
        notReposted++; processed++; consecutiveSkips = 0; retryCount = 0
        stats.notReposted++; stats.addVideo(now() - videoStartedAt)
        say("Not one of your reposts — skipping")
        return closeThen(Next.ADVANCE)
    }

    /** Retry the same video first; after maxRetries skip it and keep scanning. */
    private fun fail(reason: String, back: Boolean): Action {
        stats.failures++
        if (retryCount < cfg.maxRetries) {
            retryCount++; stats.recoveries++
            say("$reason — retrying this video ($retryCount/${cfg.maxRetries})")
            return if (back) closeThen(Next.RETRY) else { enter(State.FIND_SHARE); Action.None }
        }
        skipped++; processed++; consecutiveSkips++; retryCount = 0
        stats.skipped++; stats.addVideo(now() - videoStartedAt)
        say("$reason — skipped after ${cfg.maxRetries} retries")
        if (consecutiveSkips >= cfg.maxConsecutiveSkips)
            return stop("Stopped: $consecutiveSkips videos in a row couldn't be processed. Open a reposted video first, or check the labels (Advanced).")
        return if (back) closeThen(Next.ADVANCE) else advance()
    }

    private fun closeThen(n: Next): Action {
        next = n; closeTries = 1; enter(State.CLOSING)
        return Action.Back
    }

    private fun advance(): Action {
        videoIndex++
        enter(State.WAIT_NEXT); idleUntil = since + cfg.settle
        return Action.Swipe
    }

    private fun stop(reason: String): Action {
        state = State.DONE; stats.endedAt = now(); say(reason)
        return Action.Stop(reason)
    }

    fun nextCheckMs(): Long = when (state) {
        State.WAIT_NEXT -> maxOf(5L, idleUntil - now())
        else -> cfg.poll * 3
    }
}
