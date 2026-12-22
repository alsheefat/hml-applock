# HML Applock "ult" pack (v5)

From Termux, inside your cloned repo:

    cd ~/hml-applock
    tar -xzf ~/storage/downloads/ult.tar.gz
    git add -A
    git commit -m "ult: install on older Nokia phones, working updater, small-screen layouts"
    git push origin main

Install the APK from GitHub -> Releases -> hml-applock.apk (not "Source code (zip)").
If installing over an older build fails with a conflict, uninstall HML Applock once first.

## What is new
- minSdk 26 -> 21: installs on Android 5.0+ (older Nokia phones).
- Old-Android safety: overlay permission, PendingIntent flags, low-RAM mode (lighter animations).
- Layout attributes that need Android 8 are rewritten at build time (Gradle task compatLayouts).
- In-app updater fixed: the system "Install" confirmation was never shown; failures now show the real reason.
- Lock screen + enroll screen fit small phones (keypad / pattern / camera shrink or scroll).
- Includes everything from earlier packs (recents cover + unlock, restricted-settings flow, crash screen, layout).
