<p align="center"><img src="logo.svg" width="120" alt="ClearReposts logo"></p>
<h1 align="center">ClearReposts</h1>
<p align="center">Clear your TikTok reposts automatically, right on your Android phone.</p>
<p align="center"><a href="../../releases/latest"><b>Download the latest APK</b></a></p>

## What it does
- Reads TikTok's visible accessibility controls to locate Share and Remove repost.
- Supports multiple common button labels and can be tuned from Advanced detection settings.
- Counts a removal only after a TikTok success message or a second Share-menu check confirms the normal Repost action has returned.
- Retries once when TikTok still exposes Remove repost; ambiguous outcomes are marked unverified, never falsely counted as removed.
- Uses event-driven screen updates with a Turbo timing profile to reduce idle polling and waiting.
- Keeps scanning past videos without reposts; it no longer stops after an arbitrary number of misses.
- Uses conservative end-of-list detection when TikTok exposes enough content information.
- Shows confirmed removals, checked videos and unverified outcomes in the app and floating stop control.
- Runs locally on your phone; it does not send screen data to a server.

## Detection engine
- `Engine.kt` is a pure state machine (find Share → find Remove → apply/verify → close menu → next video). It never swipes while a video is unresolved, retries the same video up to 2 times, then skips it and carries on. It stops only after 12 videos in a row fail, or when the feed provably stops changing.
- `Detector.kt` observes the screen with targeted queries (cached view-id → per-label search → rate-limited full scan as fallback) and only runs the queries the current state needs. It caches id strings only, never node references; every cached id is re-checked against the label and dropped if stale.
- Removal is confirmed by the cheapest evidence available, in order: TikTok's "repost removed" toast, the menu closing itself, the normal Repost action returning. Remove still showing is retried, never counted.
- A video is only called "not reposted" when the menu is open, Remove is absent and the normal Repost action is visible; without that evidence it waits out the timeout and retries.
- Events are debounced into one evaluation on a background thread; waiting periods (e.g. after a swipe) read no accessibility tree at all.
- Advanced settings shows live stats: scan time, time to find Remove after Share, per-video time, recoveries, unneeded events, stale taps.

### Old vs new (design arithmetic from the code's constants, Turbo profile; not measured on a device)
| | Before | Now |
|---|---|---|
| Tree walks per 35 ms tick | 2+ full walks (4 while verifying) on the main thread | 1–3 targeted queries when cached, full scan at most every 350 ms, on a background thread |
| After tapping Remove | always waits 480 ms, then checks | acts on first evidence (toast / menu closed), 480 ms only as the fallback |
| Video that isn't a repost | about 3 × 1.25 s timeouts, then "unverified" | about 120 ms with positive evidence, not counted as a failure |
| Menu left open when skipping | possible, then swipes | menu is closed first, never swipe while it is open |

Verified by 24 JVM unit tests run in CI (labels, state transitions, retries, stale taps, unexpected menu closes, skip-and-continue, end of feed). Not verified on a real TikTok: timing and label behaviour need a run on your phone.

## How to use
1. Install the APK and enable ClearReposts in Android Accessibility settings.
2. In TikTok, open **Profile → Reposts**.
3. Open the first repost so it fills the screen.
4. Return to ClearReposts and tap **Start clearing**.
5. Keep TikTok in the foreground. The scanner locates Share, opens the menu, finds Remove repost, verifies the action, then swipes to the next video.
6. Tap **Cancel scanning** in the app or **STOP** on the floating counter whenever you want to stop.

## Detection notes
TikTok changes its labels and accessibility layout between versions, languages and devices. ClearReposts checks visible text, content descriptions and resource IDs, but some TikTok controls may not be exposed to Android accessibility. If it cannot find a control, open **Advanced detection settings** and capture the visible TikTok control tree to inspect what Android exposes.

Turbo is the default speed. Fast and Safe profiles add more waiting time for slower devices. The scanner still waits for TikTok's UI to settle before interacting, so making the timing more aggressive does not mean blindly tapping through animations.

End-of-list detection is intentionally cautious. If TikTok exposes meaningful changing content, repeated unchanged swipes can indicate the end. If it exposes no unique content, the app keeps going until you cancel rather than guessing that it is finished. For that reason, stay nearby while it runs and use the floating stop control if the viewer behaves unexpectedly.

## Build
Every push builds a debug APK with GitHub Actions and publishes it under Releases.

## Note
This app uses Android Accessibility to interact with TikTok's visible UI. TikTok updates may break automation, and automated interaction may be restricted by TikTok's terms. Use it only on your own account and review the actions while it runs.
