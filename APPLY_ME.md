# HML Applock stage 6 pack

From Termux, inside your cloned repo:

    cd ~/hml-applock
    tar -xzf ~/storage/downloads/hml-applock-stage6.tar.gz
    git add -A
    git commit -m "Stage 6: fix build, Android 7+ support, polish"
    git push origin main

Install the APK from GitHub -> Releases -> hml-applock.apk (not "Source code (zip)").

## Changes vs the "ult" pack
- Removed the Gradle script that rewrote layouts during the build (the most likely cause of the build error).
  The old-Android layout attributes are converted directly in the files instead.
- minSdk 24 (Android 7.0+) instead of 21: keeps APK signing the same as the builds that worked.
- Polish: locked apps show "Locked" in accent colour, haptic tick on toggle, build number in Settings,
  lock screen padding on Android 7.

If the build still fails: GitHub -> Actions -> the red run -> "build" -> "Build Debug APK" -> copy the red lines.
