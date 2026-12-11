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
