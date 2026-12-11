package app.clearreposts

import app.clearreposts.ScanMachine.State
import org.junit.Assert.*
import org.junit.Test

class TextAndLabelTest {
    @Test fun normalizeKeepsLettersThatTheOldRegexDestroyed() {
        // The old pattern was a class of the literal letters p,u,n,c,t,s.
        assertEquals("pause unscramble", Text.normalize("Pause, Unscramble!"))
        assertEquals("share", Text.normalize("Share"))
        assertEquals("remove repost", Text.normalize("  Remove   repost "))
        assertEquals("", Text.normalize(null))
    }

    @Test fun removeRepostIsNeverConfusedWithRepost() {
        val remove = LabelSet(listOf("remove repost", "undo repost"))
        assertTrue(remove.matches("Remove repost", null))
        assertTrue(remove.matches(null, "Remove repost, button"))
        assertTrue(remove.matches("UNDO REPOST", null))
        assertFalse(remove.matches("Repost", null))
        assertFalse(remove.matches("Repost", "Repost"))
        assertFalse(remove.matches("123 reposts", null))
        assertFalse(remove.matches("Remove repost count", null)) // text must be exact; only descriptions may continue
    }

    @Test fun normalRepostSetDoesNotMatchRemove() {
        val repost = LabelSet(listOf("repost"))
        assertTrue(repost.matches("Repost", null))
        assertFalse(repost.matches("Remove repost", null))
    }

    @Test fun shareDoesNotMatchCounters() {
        val share = LabelSet(listOf("share"))
        assertTrue(share.matches(null, "Share"))
        assertTrue(share.matches(null, "Share 1.2K"))   // description may continue after the label
        assertFalse(share.matches("1.2K shares", null))
    }
}

class ScanMachineTest {
    private var t = 10_000L
    private val cfg = EngineConfig(poll = 35, shareTimeout = 1500, menuTimeout = 1250, actionWait = 480,
        verifyTimeout = 1100, settle = 390, eventDebounce = 35)
    private fun machine() = ScanMachine(cfg) { t }
    private fun adv(ms: Long) { t += ms }
    private val sheet = Observation(otherWindow = true)

    /** First video is scanned straight away (no settle wait). */
    private fun ready(m: ScanMachine, sig: String? = null) {
        assertEquals(Action.None, m.onObservation(Observation(signature = sig)))
        assertEquals(State.FIND_SHARE, m.state)
    }

    private fun nextVideo(m: ScanMachine, sig: String?) {
        adv(cfg.settle)
        assertEquals(Action.None, m.onObservation(Observation(signature = sig)))
        assertEquals(State.FIND_SHARE, m.state)
    }

    private fun openSheetAndTapRemove(m: ScanMachine) {
        assertEquals(Action.ClickShare, m.onObservation(Observation(share = true)))
        adv(80)
        assertEquals(Action.ClickRemove, m.onObservation(Observation(remove = true, otherWindow = true)))
    }

    @Test fun happyPathWithToast() {
        val m = machine(); ready(m)
        openSheetAndTapRemove(m)
        adv(100); assertEquals(Action.Back, m.onObservation(Observation(otherWindow = true, toast = true)))
        adv(130); assertEquals(Action.Swipe, m.onObservation(Observation(share = true)))
        assertEquals(1, m.removed); assertEquals(1, m.processed); assertEquals(0, m.skipped)
        assertEquals(State.WAIT_NEXT, m.state)
    }

    @Test fun toastConfirmsEvenIfRemoveNodeIsStale() {
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        adv(30); assertEquals(Action.Back, m.onObservation(Observation(remove = true, otherWindow = true, toast = true)))
        assertEquals(1, m.removed)
    }

    @Test fun menuThatClosesItselfConfirmsImmediatelyWithoutFixedWait() {
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        adv(40)
        assertEquals(Action.Swipe, m.onObservation(Observation(share = true)))   // 40 ms < actionWait (480)
        assertEquals(1, m.removed)
    }

    @Test fun normalRepostReturningInMenuMeansRemovedNotRetry() {
        // Regression: the old code treated "Repost is visible" as "still reposted" and retried.
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        adv(60)
        assertEquals(Action.Back, m.onObservation(Observation(otherWindow = true, repost = true)))
        assertEquals(1, m.removed); assertEquals(0, m.stats.recoveries)
    }

    @Test fun removalWithoutAnyEvidenceWaitsForActionWait() {
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        adv(100); assertEquals(Action.None, m.onObservation(sheet))
        adv(400); assertEquals(Action.Back, m.onObservation(sheet))
        assertEquals(1, m.removed)
    }

    @Test fun confirmationDialogIsAcceptedOnce() {
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        val dialog = Observation(confirmDialog = true, confirmButton = true, otherWindow = true)
        adv(60); assertEquals(Action.ClickConfirm, m.onObservation(dialog))
        adv(60); assertEquals(Action.None, m.onObservation(dialog))             // not tapped twice
        adv(200); assertEquals(Action.Back, m.onObservation(dialog))
        assertEquals(1, m.removed)
    }

    @Test fun removeStillVisibleIsRetriedThenSkippedWithBackNeverSwipingMidVideo() {
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        val actions = ArrayList<Action>()
        var guard = 0
        while (Action.Swipe !in actions && guard++ < 400) {
            adv(100)
            val obs = if (m.state == State.CLOSING) Observation(share = true) else Observation(remove = true, otherWindow = true)
            val a = m.onObservation(obs)
            if (a != Action.None) actions += a
        }
        assertTrue("never reached a swipe", Action.Swipe in actions)
        assertEquals(Action.Swipe, actions.last())
        assertEquals(Action.Back, actions[actions.size - 2])           // menu closed before leaving the video
        assertEquals(1, m.skipped); assertEquals(0, m.removed)
        assertTrue(m.stats.recoveries >= cfg.maxRetries)
        assertEquals(1, actions.count { it == Action.Swipe })
    }

    @Test fun notRepostedWithPositiveEvidenceIsSkippedFastAndNotCountedAsFailure() {
        val m = machine(); ready(m)
        assertEquals(Action.ClickShare, m.onObservation(Observation(share = true)))
        adv(60); assertEquals(Action.None, m.onObservation(Observation(otherWindow = true, repost = true)))
        adv(cfg.sheetSettle); assertEquals(Action.Back, m.onObservation(Observation(otherWindow = true, repost = true)))
        adv(130); assertEquals(Action.Swipe, m.onObservation(Observation(share = true)))
        assertEquals(1, m.notReposted); assertEquals(0, m.skipped); assertEquals(0, m.removed)
    }

    @Test fun missingRemoveWithoutEvidenceIsNotCalledNotReposted() {
        val m = machine(); ready(m)
        m.onObservation(Observation(share = true))
        adv(1300)
        assertEquals(Action.Back, m.onObservation(sheet))          // timeout -> close menu, retry the same video
        assertEquals(0, m.notReposted)
        assertEquals(1, m.stats.recoveries)
    }

    @Test fun menuClosingUnexpectedlyReopensOnTheSameVideo() {
        val m = machine(); ready(m)
        assertEquals(Action.ClickShare, m.onObservation(Observation(share = true)))
        adv(100); assertEquals(Action.None, m.onObservation(Observation(share = true)))       // still animating
        adv(250); assertEquals(Action.None, m.onObservation(Observation(share = true)))       // closed -> retry scheduled
        assertEquals(State.FIND_SHARE, m.state)
        assertEquals(Action.ClickShare, m.onObservation(Observation(share = true)))           // reopened
        assertEquals(1, m.videoIndex); assertEquals(1, m.stats.menuClosed)
    }

    @Test fun missingShareNeverPressesBackAndSkipsAfterRetries() {
        val m = machine(); ready(m)
        val actions = ArrayList<Action>()
        var guard = 0
        while (actions.isEmpty() && guard++ < 200) { adv(100); val a = m.onObservation(Observation()); if (a != Action.None) actions += a }
        assertEquals(listOf<Action>(Action.Swipe), actions)
        assertEquals(1, m.skipped)
    }

    @Test fun scanContinuesAfterAFailedVideo() {
        val m = machine(); ready(m, "one")
        var guard = 0
        while (m.state != State.WAIT_NEXT && guard++ < 200) { adv(100); m.onObservation(Observation()) }
        assertEquals(1, m.skipped)
        nextVideo(m, "two")
        openSheetAndTapRemove(m)
        adv(40); assertEquals(Action.Swipe, m.onObservation(Observation(share = true)))
        assertEquals(1, m.removed); assertEquals(1, m.skipped); assertEquals(2, m.processed)
        assertNotEquals(State.DONE, m.state)
    }

    @Test fun staleTapRollsBackAndRetriesWithoutBurningARetry() {
        val m = machine(); ready(m)
        assertEquals(Action.ClickShare, m.onObservation(Observation(share = true)))
        m.onActionFailed()
        assertEquals(State.FIND_SHARE, m.state)
        adv(30); assertEquals(Action.ClickShare, m.onObservation(Observation(share = true)))
        assertEquals(1, m.stats.staleActions); assertEquals(0, m.stats.recoveries)
    }

    @Test fun staleRemoveTapRollsBackToFindRemove() {
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        m.onActionFailed()
        assertEquals(State.FIND_REMOVE, m.state)
        adv(30); assertEquals(Action.ClickRemove, m.onObservation(Observation(remove = true, otherWindow = true)))
    }

    @Test fun tooManyConsecutiveSkipsStopsInsteadOfWanderingForever() {
        val m = machine(); ready(m)
        var stop: Action.Stop? = null
        var guard = 0
        while (stop == null && guard++ < 5000) {
            adv(100)
            val a = m.onObservation(Observation())
            if (a is Action.Stop) stop = a
        }
        assertNotNull(stop)
        assertEquals(cfg.maxConsecutiveSkips, m.skipped)
        assertEquals(State.DONE, m.state)
        assertTrue(stop!!.reason.contains("in a row"))
    }

    @Test fun unchangedFeedIsNudgedAndEventuallyEnds() {
        val m = machine(); ready(m, "a")
        // finish video one quickly as "not reposted" so we reach WAIT_NEXT
        m.onObservation(Observation(share = true)); adv(60)
        m.onObservation(Observation(otherWindow = true, repost = true)); adv(cfg.sheetSettle)
        m.onObservation(Observation(otherWindow = true, repost = true)); adv(130)
        assertEquals(Action.Swipe, m.onObservation(Observation(share = true)))
        var swipes = 0
        var stop: Action.Stop? = null
        var guard = 0
        while (stop == null && guard++ < 100) {
            adv(cfg.settle)
            when (val a = m.onObservation(Observation(signature = "a"))) {      // feed never changes
                Action.Swipe -> swipes++
                is Action.Stop -> stop = a
                else -> {}
            }
        }
        assertEquals(cfg.endAfterNudges - 1, swipes)
        assertNotNull(stop); assertTrue(stop!!.reason.contains("end"))
    }

    @Test fun changedSignatureProceedsToScan() {
        val m = machine(); ready(m, "a")
        m.onObservation(Observation(share = true)); adv(60)
        m.onObservation(Observation(otherWindow = true, repost = true)); adv(cfg.sheetSettle)
        m.onObservation(Observation(otherWindow = true, repost = true)); adv(130)
        m.onObservation(Observation(share = true))
        nextVideo(m, "b")
        assertEquals(2, m.videoIndex)
    }

    @Test fun observationRequestsAreMinimalPerState() {
        val m = machine()
        assertEquals(W_SIGNATURE, m.wants())                         // first video: identify it, nothing else
        ready(m)
        assertTrue(m.wants() and W_SHARE != 0); assertEquals(0, m.wants() and W_CONFIRM)
        m.onObservation(Observation(share = true))
        assertTrue(m.wants() and W_REMOVE_FIRST != 0)
        adv(60); m.onObservation(Observation(otherWindow = true, repost = true)); adv(cfg.sheetSettle)
        m.onObservation(Observation(otherWindow = true, repost = true))
        assertEquals(State.CLOSING, m.state); assertEquals(0, m.wants())
        adv(130); m.onObservation(Observation(share = true))
        assertEquals(0, m.wants())                                    // swiping: no tree access at all
        assertTrue(m.idleUntil > t)
    }

    @Test fun notInTikTokDoesNotBurnTheShareTimeout() {
        val m = machine(); ready(m)
        adv(1400); m.onNotInTikTok()
        adv(1400)
        assertEquals(Action.None, m.onObservation(Observation()))   // would have timed out without the reset
    }

    @Test fun statsSummaryReportsCounts() {
        val m = machine(); ready(m); openSheetAndTapRemove(m)
        adv(40); m.onObservation(Observation(share = true))
        m.stats.addDetect(2_500_000)
        val s = m.stats.summary(t)
        assertTrue(s.contains("removed 1")); assertTrue(s.contains("2.5 ms"))
    }
}
