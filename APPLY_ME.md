# HML Applock fix pack

Copy the `app/` folder over your repo's `app/` folder (same paths, overwrite when asked), then commit and push.
Your GitHub workflow builds the APK and the in-app updater offers it.

## New files
- app/src/main/java/com/hmlai/applock/GuardCache.kt
- app/src/main/java/com/hmlai/applock/Fx.kt
- app/src/main/java/com/hmlai/applock/PermissionGuide.kt
- app/src/main/res/layout/header_main.xml
- app/src/main/res/anim/hml_enter.xml, hml_exit.xml, hml_pop_enter.xml, hml_pop_exit.xml

## Replaced files
- ApplockAccessibilityService.kt, AppGuardService.kt, LockScreenActivity.kt, LockSupport.kt,
  MainActivity.kt, SettingsActivity.kt, UpdateUi.kt
- res/layout/activity_main.xml, res/layout/item_app_lock.xml
- res/values/themes.xml, res/xml/accessibility_service_config.xml

## What changed
1. Recents shield: only real Recents screens trigger it (notification shade and the clipboard "copied" popup no longer do),
   and it is only shown when a locked app is actually in Recents.
2. Speed: cached lock/hardware state, event filtering, recycled app list with lazy icons, throttled update check.
3. Animations: screen transitions, lock screen fade/pop, key press feedback, shake on wrong input, animated list.
4. First-run permission flow incl. Android 13+ "Allow restricted settings" step (before Accessibility).
5. Bugs: wrong app unlocked when two locked apps open back to back (onNewIntent), flow stuck after denying notifications,
   update check on every resume, stale red error text, cramped logo picker, duplicate update prompts.

If the build fails, send me the Gradle error text and I'll fix it.

## v2 (launch crash fix)
MainActivity inflated the header with the RecyclerView as parent before a LayoutManager was set,
which throws and crashes the app at startup. The LayoutManager is now set first.
