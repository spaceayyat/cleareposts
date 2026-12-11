# ClearReposts

Removes your TikTok reposts automatically using an Android accessibility service.

## Build
No Android Studio? Push this folder to a GitHub repo; the included workflow (Actions → Build APK) produces app-debug.apk as a downloadable artifact.

1. Open this folder in Android Studio (Koala or newer). It will sync Gradle and create the wrapper.
2. Run on a device or build an APK: Build → Build APK(s).

## Use
1. Open the app, tap **Enable accessibility service**, and turn on ClearReposts.
   (If Android says "restricted setting": App info for ClearReposts → ⋮ → Allow restricted settings.)
2. In TikTok go to Profile → Reposts tab and tap your first reposted video.
3. Return to ClearReposts and tap **Start clearing**.

It opens Share, taps "Remove repost", swipes to the next video and repeats. It stops
after 8 videos in a row without a repost, or when you tap Stop.

## If nothing happens
Use **Dump TikTok screen** in the app, with a reposted video's Share sheet open. It lists the exact button names; put them in the label fields.

## If TikTok changes its UI
Edit `removeLabels` / `shareLabels` in `RepostCleanerService.kt` (English UI labels). 
Use Android Studio's Layout Inspector to see the current labels.

## Notes
- Works only on-device; nothing is sent anywhere.
- Automating TikTok may go against its Terms of Service; use at your own risk and keep runs modest.
- Untested on a real device (no emulator here) — expect to tweak labels/timing.
