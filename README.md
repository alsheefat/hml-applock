# HML Applock — Stage 1

Lightweight, fully-offline Android app locker with a GenZ neon-glass UI, built for low-RAM devices such as the Nokia 3.4.

## Unlock options

- Fingerprint / device biometrics (system `BiometricPrompt`)
- PIN, Password, Pattern (salted SHA-256 stored locally)
- Offline Face Lock, Eye Lock (blink liveness), Voice Lock (on-device acoustic voiceprint)

Any enabled lock unlocks the protected app.

## Protection

- Per-app locking via Usage Stats + Accessibility service
- Anti-uninstall guard (Accessibility screen guard + Device Admin)
- Recents/close-tab privacy shield and `FLAG_SECURE` lock screen
- Auto re-lock on screen off, boot/restart watchdog
- Customizable launcher logo (HML Classic + cyber/glass and stealth disguises)

## Build & release

Every push to GitHub runs `.github/workflows/build-debug.yml` in **this repo** to build `app-debug.apk`, upload it as an artifact, and publish it as `hml-applock.apk` on a GitHub Release (`build-<run>`); the app checks that release for in-app updates.

Stage 1 is intentionally dependency-light (AndroidX + Biometric + Material + OkHttp + org.json) so it stays fast on entry-level phones.
