# TabS9FE LiveBlur (One UI 7)

**Real-time One UI 7 Gaussian Live Blur, Flagship `HighEnd` Animations & Frosted Glass for Samsung Galaxy Tab S9 FE (`SM-X510`).**

[![Status](https://img.shields.io/badge/Status-Experimental%20(v1.1.0)-orange)](#requirements--compatibility)
[![Target](https://img.shields.io/badge/Device-Galaxy%20Tab%20S9%20FE%20(SM--X510)-1428A0)](#requirements--compatibility)
[![One UI](https://img.shields.io/badge/One%20UI-7.0%20(Android%2015)-0381FE)](#requirements--compatibility)
[![Framework](https://img.shields.io/badge/Framework-ReLSPosed%20%7C%20LSPosed%20%2B%20Magisk-success)](#requirements--compatibility)

> [!WARNING]
> **Experimental & AI-Made Community Port — Read Before Using!**
> - **Made with AI:** Full transparency — this port was built using **Antigravity** with **Gemini Neon**.
> - **Ported from [`teteonauta/TabS10FE-LiveBlur`](https://github.com/teteonauta/TabS10FE-LiveBlur):** Adapted specifically from One UI 9 (Tab S10 FE) to **One UI 7 / Android 15** on the **Galaxy Tab S9 FE (`SM-X510`, Exynos 1380)**.
> - **Tested Environment:** Galaxy Tab S9 FE Wi-Fi (`SM-X510`, One UI 7.0 / Android 15) rooted with **Magisk**, **ReLSPosed**, and **YetAnotherBootloopProtector**.
> - **Use at your own risk:** Always keep a bootloop protector (such as `YetAnotherBootloopProtector`) installed when modifying `SystemUI` or `System Framework`.

---

## 1. Overview & How It Works

On the **Samsung Galaxy Tab S9 FE (`SM-X510`, Exynos 1380 / Mali-G68)** running **One UI 7 (Android 15)**, Samsung's stock `/system/bin/surfaceflinger` already has both Kawase and **true Gaussian** background blur compiled in (`Background Blurs Enabled (Gaussian algorithm)`), and `framework.jar` already uses standard `SurfaceControl$Transaction.setBlurRegions` and `setBackgroundBlurRadius` natively.

However, Samsung disables live blur and flagship animations across four layers on FE tablets:

1. **System properties:** `ro.surface_flinger.supports_background_blur` is omitted at boot, and Android 15's default 2-pass Kawase blur filter produces dot-matrix / diagonal banding artifacts at large radii.
2. **Floating & CSC feature flags:** `floating_feature.xml` omits `SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_3D_SURFACE_TRANSITION_FLAG` (falling back to static `CAPTURED_BLUR`) and sets `SEC_FLOATING_FEATURE_LAUNCHER_CONFIG_ANIMATION_TYPE` to `LowEnd`.
3. **Static `CoreRune` & `QpRune` booleans:** `CoreRune.FW_WINDOW_BLUR_SUPPORTED` and `CoreRune.FW_STACKED_BLUR_SUPPORTED` initialize as `false` in Zygote, and SystemUI's `QpRune` selects `QUICK_PANEL_BLUR_MASSIVE` (captured blur) instead of `QUICK_PANEL_BLUR_DEFAULT` (real-time blur).
4. **Stubbed native `ColorCurve` JNI:** In stock `/system/lib64/libandroid_runtime.so`, `nativeSetBackgroundBlurColorCurve` is compiled as a no-op stub.

**TabS9FE LiveBlur** unlocks smooth, artifact-free **Gaussian** live blur across the Quick Panel, Notification Center, Volume Panel, App Drawer, Recents, and 60+ Samsung apps & dialogs—plus `HighEnd` One UI Home animations—using two lightweight components:

### A. Companion Magisk Module (`magisk-module/`)
Sets five early-boot properties via [`magisk-module/system.prop`](magisk-module/system.prop) so `SurfaceFlinger` boots with its hardware **Gaussian** blur pipeline enabled:

```properties
ro.surface_flinger.supports_background_blur=1
ro.sf.blurs_are_expensive=0
persist.sys.sf.disable_blurs=0
ro.launcher.blur.appLaunch=1
debug.renderengine.blur_algorithm=gaussian
```

### B. ReLSPosed / LSPosed Module (`app/`)
Entry point: `com.tabs9fe.liveblur.LiveBlurHook` ([`xposed_init`](app/src/main/assets/xposed_init)).

- **[`LiveBlurHook.kt`](app/src/main/java/com/tabs9fe/liveblur/LiveBlurHook.kt)** — Hooks `SemFloatingFeature`, `SemCscFeature`, `SystemProperties`, `CrossWindowBlurListeners`, and `ActivityManager.isHighEndGfx()`; flips One UI 7 `CoreRune` and SystemUI `QpRune` flags; tunes extreme blur radii (`<= 150px`) on `SurfaceControl$Transaction.setBlurRegions` and `setBackgroundBlurRadius`; and hooks `View.semSetBlurInfo` / `View.invalidateBlurBackground` so ART deoptimizes cached `CoreRune` checks.
- **[`RuneFlags.kt`](app/src/main/java/com/tabs9fe/liveblur/RuneFlags.kt)** — Uses `Unsafe.putBooleanVolatile` to flip Zygote-preloaded static `boolean` fields in `com.samsung.android.rune.CoreRune` and `com.android.systemui.QpRune` with write verification and rollback.
- **[`FrostedBlurOverlay.kt`](app/src/main/java/com/tabs9fe/liveblur/FrostedBlurOverlay.kt)** — Hooks `BackgroundBlurDrawable.draw(Canvas)` (adapted for One UI 7's `mCornerRadiusTL/TR/BL/BR` and `float` `mAlpha` fields) to synthesize Samsung's missing `SemBlurInfo$ColorCurve` Light/Dark frosted tints and clean Quick Panel glass styling.

---

## Screenshots

| Quick Panel (Wallpaper) | Quick Panel over Play Store |
| :---: | :---: |
| ![Quick Panel over Wallpaper](photos/quick-panel-wallpaper.jpg) | ![Quick Panel over Play Store](photos/quick-panel-white-app.jpg) |

| Notification Panel & Live Timer | Lockscreen Widgets & Now Bar |
| :---: | :---: |
| ![Notification Panel & Live Timer](photos/notifications-live.jpg) | ![Lockscreen Widgets & Now Bar](photos/lockscreen-widgets-nowbar.jpg) |

| Home Screen Clock & Weather Widgets | App Drawer Live Blur |
| :---: | :---: |
| ![Home Screen Clock & Weather Widgets](photos/homescreen-clock-weather-blur.jpg) | ![App Drawer Live Blur](photos/app-drawer-blur.jpg) |

| Recents Overview Live Blur | Floating Taskbar Live Blur |
| :---: | :---: |
| ![Recents Overview Live Blur](photos/recents-blur.jpg) | ![Floating Taskbar Live Blur](photos/floating-taskbar-blur.jpg) |

| Volume Slider Live Blur | Samsung Browser Popup Menu |
| :---: | :---: |
| ![Volume Slider Live Blur](photos/volume-slider-blur.jpg) | ![Samsung Browser Popup Menu](photos/samsung-browser-menu-blur.jpg) |

---

## 2. Requirements & Compatibility

| Requirement | Details |
| :--- | :--- |
| **Tested Device** | Samsung Galaxy Tab S9 FE Wi-Fi (`SM-X510`, Exynos 1380) |
| **OS / Firmware** | One UI 7.0 (Android 15). *May also work on `SM-X516B` (5G) or `SM-X610`/`SM-X616B` (Tab S9 FE+) running One UI 7, though tested specifically on `SM-X510`.* |
| **Root Manager** | **Magisk** (or **KernelSU**) — required to apply `magisk-module/system.prop` before `SurfaceFlinger` boots |
| **Xposed Framework** | **ReLSPosed** or **LSPosed** (Xposed API `82+`, `minSdk 31`, `targetSdk 35`) |

---

## 3. Installation

1. Download **`TabS9FELiveBlur-v1.1.0-oneui7.apk`** and **`TabS9FE-LiveBlur-SurfaceFlinger-v1.1.0.zip`** from the **[Releases](../../releases)** page.
2. Open **Magisk** (or **KernelSU**) → **Modules** → **Install from storage** → flash `TabS9FE-LiveBlur-SurfaceFlinger-v1.1.0.zip` *(do not reboot yet)*.
3. Install **`TabS9FELiveBlur-v1.1.0-oneui7.apk`**.
4. Open **ReLSPosed** (or **LSPosed**) → **Modules** → enable **`TabS9FE LiveBlur`** → tap **⋮** → **Apply recommended scope** *(make sure **System Framework (`android`)**, **System UI (`com.android.systemui`)**, and **One UI Home (`com.sec.android.app.launcher`)** are checked)*.
5. **Reboot your tablet** (full reboot so `SurfaceFlinger` loads the Gaussian blur `system.prop` flags).

---

## 4. Building from Source

### Prerequisites
- **JDK 17** (e.g. Eclipse Temurin 17 LTS)
- **Android SDK** with `platforms;android-35` and `build-tools;35.0.0`

### Build the ReLSPosed / LSPosed APK
```bash
echo "sdk.dir=/path/to/your/Android/Sdk" > local.properties
./gradlew :app:assembleDebug
```
The compiled APK will be at `app/build/outputs/apk/debug/app-debug.apk`.

### Package the Companion Magisk ZIP
```bash
cd magisk-module
zip -r ../TabS9FE-LiveBlur-SurfaceFlinger-v1.1.0.zip .
```

---

## 5. Credits & References

- **[TabS10FE-LiveBlur](https://github.com/teteonauta/TabS10FE-LiveBlur)** by **teteonauta** — Original project that this One UI 7 Tab S9 FE version was ported from.
- **[OneUI-9-Native-Blur](https://github.com/RaphaelSolis/OneUI-9-Native-Blur)** by **RaphaelSolis** — Original architectural reference for flipping `CoreRune` flags via `Unsafe`.
- **[glass-ui](https://github.com/AurelioMo/glass-ui)** by **AurelioMo** — Visual reference for frosted glass styling.
- **[Xposed Framework API 82](https://api.xposed.info/)**, **[ReLSPosed / LSPosed](https://github.com/LSPosed/LSPosed)**, and **[Magisk](https://github.com/topjohnwu/Magisk)**.
