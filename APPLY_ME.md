# HML Applock fix pack v4 (tar.gz)

From Termux, inside your cloned repo:

    cd ~/hml-applock
    tar -xzf ~/storage/downloads/hml-applock-fix.tar.gz
    git add -A
    git commit -m "Fix pack v4: recents unlock cover, restricted settings flow, layout"
    git push origin main

Install the APK from GitHub -> Releases -> hml-applock.apk (not "Source code (zip)").

## v4 changes
1. Recents: fully opaque full-screen cover ("Recents Locked") + the unlock screen opens like a locked app.
   After unlocking, Recents reopens uncovered.
2. Recents is only covered when a locked app is really in it (card text + usage events).
3. Permission flow starts with "Allow restricted settings" (Android 13+), with Try Accessibility / Open App info buttons.
4. Unfinished permissions are asked again on every launch and every time you return from a settings screen;
   a "Setup incomplete" banner on the main screen restarts the flow.
5. Main screen layout reworked (top bar, status card, section titles, cleaner rows).
