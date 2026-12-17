# HML Applock — Stage 1

Lightweight, fully-offline Android app locker with a GenZ neon-glass UI, built for low-RAM devices such as the Nokia 3.4.

## Unlock options

- Fingerprint / device biometrics (system `BiometricPrompt`)
- PIN, Password, Pattern (salted SHA-256 stored locally)
- Offline Face Lock, Eye Lock (blink liveness), Voice Lock (on-device acoustic voiceprint)

Only methods supported by the device are shown. Any enabled lock unlocks the protected app, and once a lock is active **HML Applock itself is locked with that same lock**.

## Protection

- Per-app locking via Usage Stats + Accessibility service
- Anti-uninstall guard (Accessibility screen guard + Device Admin)
- Recents/close-tab privacy shield and `FLAG_SECURE` lock screen
- Auto re-lock on screen off, boot/restart watchdog

## App screens

- **Main** — unlock methods and a searchable list of apps to protect
- **Settings** — a separate section for permissions, security shields, launcher logo/disguise and updates

All emoji were replaced with vector icons. Permissions are simplified: runtime permissions (notifications) pop up directly, and special access opens Android settings one guided step at a time.

## Updates

Updates behave like HML Agent: a dialog pops up whenever a newer GitHub Release exists. The app downloads the APK and hands it to Android's PackageInstaller while preserving your settings and locks.

## Install

Download **`hml-applock.apk`** from the latest release, not the repository **Download ZIP** source archive:

https://github.com/alsheefat/hml-applock/releases/latest/download/hml-applock.apk

Tap the APK to install it. Do not try to extract it—an APK is a zip-based package, and extracting it will fail or produce no installer.

## Build & release

Every push to GitHub runs `.github/workflows/build-debug.yml` in **this repo** to build `app-debug.apk`, upload it as an artifact, and publish it as `hml-applock.apk` on a GitHub Release (`build-<run>`); the app checks that release for in-app updates.
