# HML Applock fix pack v3 (tar.gz)

From Termux, inside your cloned repo:

    cd ~/hml-applock
    tar -xzf ~/storage/downloads/hml-applock-fix.tar.gz
    git add -A
    git commit -m "Fix pack v3: crash screen, faster lock, smoother animations"
    git push origin main

The archive only contains the changed files (same paths as the repo), so extracting it overwrites them in place.
Install the APK from GitHub -> Releases -> hml-applock.apk (not "Source code (zip)").

## What is in v3
- Crash screen (CrashReporter.kt, CrashActivity.kt, HmlApp.kt, AndroidManifest.xml): shows the exact error with Copy/Share/Restart.
- Launch crash fix (LayoutManager set before inflating the header).
- Recents shield only on the real Recents screen and only when a locked app is there.
- Lock only counts as active when a method is really enabled (no more instantly-closing lock screens).
- Cached lock state, filtered accessibility events, recycled app list with lazy icons.
- Guided permissions on first open incl. Android 13+ "Allow restricted settings"; no nagging (24h snooze).
- Animations: screen transitions, lock screen fade/pop, key squish, shake + haptics, list row slide-in, text fades.
