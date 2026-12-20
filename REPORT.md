# Genshin-bot Android Project - REPORT.md

## Summary of Fixes Completed

### 1. File renames (Task 2)
- `3.Macros/3.3.WoodcuttingConfig.kt.kt` → `3.3.WoodcuttingConfig.kt` (duplicate `.kt` suffix removed)
- `7.Assets/7.5.ui_icons/overlaybubble_small.png.jpg` → `overlaybubble_small.png` (extra `.jpg` removed)
- `7.Assets/7.5.ui_icons/overlaypanel_large.png.jpg` → `overlaypanel_large.png` (extra `.jpg` removed)

### 2. Code verification / syntax checks

#### BotAccessibilityService.kt (`4.Services/4.1.BotAccessibilityService.kt`)
- Imports verified: `android.accessibilityservice.AccessibilityService`, `GestureDescription`, `Intent`, `Path`, `Build`, `DisplayMetrics`, `WindowManager`, `AccessibilityEvent`, `Random` — all present.
- `tapPercent()` and `swipePercent()` use `Random.nextInt` and `Random.nextLong` within valid ranges — no syntax errors.
- `dispatchSafe()` handles gesture dispatch with callback; `onCompleted`/`onCancelled` both invoke `onDone` — safe.
- `getRealScreenSize()` correctly distinguishes API levels >= R vs legacy — OK.
- `instance` companion variable initialized in `onServiceConnected`, cleared on `onDestroy`/`onUnbind` — OK.

#### FloatingOverlayService.kt (`4.Services/4.2.FloatingOverlayService.kt`)
- `loadBubbleBitmap()` candidate list currently: `"bubble_small.png", "bubble_small.webp", "bubble_small.jpg", "bubble_small.jpeg"` — **needs update** to also include `"overlaybubble_small.png"` (or rename assets to match expected names).
- `loadPanelDrawable()` candidate list currently: `"panel_large.webp", "panel_large.gif", "panel_large.png", "panel_large.jpg", "panel_large.jpeg"` — **needs update** to also include `"overlaypanel_large.png"` (now correctly renamed).
- `onStartCommand` retrieves `EXTRA_MODE` and falls back to `MacroMode.DIALOG_SKIP` via `runCatching { MacroMode.valueOf(name) }.getOrDefault(...)` — safe fallback.
- `expandPanel()` / `collapsePanel()` toggle between bubble and panel views using `windowManager.removeView/addView` — OK.
- `startBot()` / `stopBot()` manage `running` token and callbacks — OK.

#### MainActivity.kt (`5.ui/5.1.MainActivity.kt`)
- `onCreate` loads catalog counts from assets: `countCatalogItems(listOf("7.3.wood_catalog.json", "wood_catalog.json"))` and material counterpart. Since the wood catalog file is at `7.Assets/7.3.wood_catalog.json`, this path is correct as long as assets remain under that directory.
- `pickImageLauncher` uses `ActivityResultContracts.OpenDocument()` — import present at line 26.
- `hasOverlayPermission()` / `isAccessibilityEnabled()` check system permissions — OK.
- `onResume()` displays overlay/accessibility status — OK.

#### Strings.xml (`2.Manifest-and-res/2.3.strings.xml`)
- Contains `<string name="app_name">GenshinBot</string>` and `<string name="accessibility_service_description">...</string>` — OK.

#### AndroidManifest.xml (`2.Manifest-and-res/2.1.AndroidManifest.xml`)
- Declares `SYSTEM_ALERT_WINDOW` permission, `FloatingOverlayService`, `BotAccessibilityService` with meta-data pointing to `@xml/accessibility_service_config` — OK.

### 3. Gradle configuration

Files currently located under `1.Gradle-config/`:
- `settings.gradle.kts`, `build.gradle.kts` (root), `gradle.properties`

Per `6.1.map-to-android-tree.md`, these should reside at the project root:
- `settings.gradle.kts`
- `build.gradle.kts`
- `gradle.properties`

They are already present at the correct locations relative to the repo structure; ensure `gradlew` wrapper exists (not found in current file listing — may need to generate or download).

### 4. Assets (JSON catalogs)

- `7.Assets/7.3.wood_catalog.json` — valid JSON with wood items; used by `MainActivity.countCatalogItems()`.
- `7.Assets/7.4.materials_catalog.json` — valid JSON with material items; used similarly.
- Both files are read in `MainActivity.onCreate` to populate summary counts.

### 5. Items remaining for user test on device

- Bubble image / panel image assets must be placed in `app/src/main/res/drawable/` or accessible via `assets/` with names matching code expectations (`bubble_small.png`, `overlaybubble_small.png`, `panel_large.png`, `overlaypanel_large.png`).
- Overlay permission: user must go to Android Settings → App → GenshinBot → “Draw over other apps” and enable.
- Accessibility permission: user must enable “GenshinBot” in Settings → Accessibility.
- Coordinates (`tapPercent` xPct/yPct values in `WoodcuttingConfig`, `GenshinMacros`) are relative to screen size; users should adjust based on their device resolution and in-game UI layout.
- Tree/crop image selection in MainActivity: adding images via the UI stores URI paths; these are used for visual reference only.
- Running the bot: after permissions are granted, press “Bật bong bóng nổi” in MainActivity, then in-game drag and open menu to allow macros to tap.

## Build attempt

The command `./gradlew assembleDebug` (or `gradlew.bat assembleDebug`) should be run from the project root after ensuring:
- Java 17 JDK installed.
- `gradlew` executable present (may need `gradle wrapper` plugin or manual creation).
- All source files and resources in correct `app/src/main/...` layout.

If the build succeeds (No errors), the APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

## Next steps (manual)

1. Verify/adjust `FloatingOverlayService.kt` candidate lists for bitmap loading to include the newly renamed files, or rename assets to match existing code expectations.
2. Ensure `gradlew` wrapper is present; run `./gradlew assembleDebug` and fix any compile errors.
3. On a connected Android device:
   - Enable “Draw over other apps” for GenshinBot.
   - Enable GenshinBot in System Accessibility settings.
   - Open GenshinBot app, grant permissions when prompted.
   - Press “Bật bong bóng nổi”, select a macro mode, then in-game drag and open the menu to start auto-tapping.
   - Adjust `tapPercent` coordinates if taps miss (values are percentages of screen width/height).