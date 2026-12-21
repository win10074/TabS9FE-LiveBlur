package com.tabs9fe.liveblur

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class LiveBlurHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val packageName = lpparam.packageName ?: return
        val classLoader = lpparam.classLoader ?: return

        hookSemFloatingFeature(packageName, classLoader)
        hookSemCscFeature(packageName, classLoader)
        hookSystemProperties(packageName, classLoader)
        hookCrossWindowBlurListeners(packageName, classLoader)
        hookActivityManager(packageName, classLoader)
        installOneUi7BlurHooks(packageName, classLoader)

        if (packageName == "com.android.systemui") {
            applySystemUiQpRuneFlags(packageName, classLoader)
        }
    }

    private fun installOneUi7BlurHooks(packageName: String, classLoader: ClassLoader) {
        if (!coreHooksInstalled.compareAndSet(false, true)) return

        val unhooks = mutableListOf<XC_MethodHook.Unhook>()
        var coreFlags: RuneFlags? = null
        try {
            val coreRuneClass = XposedHelpers.findClassIfExists("com.samsung.android.rune.CoreRune", classLoader)
            if (coreRuneClass != null) {
                coreFlags = RuneFlags(coreRuneClass, CORE_RUNE_BLUR_FLAGS)
                coreFlags.apply(TAG, packageName, "CoreRune")
            }

            val viewClass = XposedHelpers.findClassIfExists("android.view.View", classLoader)
            val blurInfoClass = XposedHelpers.findClassIfExists("android.view.SemBlurInfo", classLoader)
            if (viewClass != null && blurInfoClass != null) {
                runCatching {
                    val semSetBlurInfo = viewClass.getMethod("semSetBlurInfo", blurInfoClass)
                    // Hooking semSetBlurInfo forces ART deoptimization of cached CoreRune booleans
                    // and tags BackgroundBlurDrawable owners for FrostedBlurOverlay.
                    unhooks += XposedBridge.hookMethod(
                        semSetBlurInfo,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (param.args[0] != null && firstSemBlurLogged.compareAndSet(false, true)) {
                                    XposedBridge.log("$TAG [$packageName]: View.semSetBlurInfo active on One UI 7")
                                }
                            }

                            override fun afterHookedMethod(param: MethodHookParam) {
                                FrostedBlurOverlay.tagOwnerView(param.thisObject)
                            }
                        }
                    )
                }

                runCatching {
                    val invBlurBg = viewClass.getDeclaredMethod("invalidateBlurBackground")
                    unhooks += XposedBridge.hookMethod(
                        invBlurBg,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                FrostedBlurOverlay.tagOwnerView(param.thisObject)
                            }
                        }
                    )
                }
            }

            // Tune huge Samsung blur radii on SurfaceControl$Transaction.setBlurRegions and
            // setBackgroundBlurRadius so Exynos 1380's AOSP Kawase blur stays silky smooth without
            // diagonal cross-hatch banding artifacts.
            runCatching {
                val scClass = XposedHelpers.findClassIfExists("android.view.SurfaceControl", classLoader)
                val txClass = XposedHelpers.findClassIfExists("android.view.SurfaceControl\$Transaction", classLoader)
                if (scClass != null && txClass != null) {
                    val setBlurRegions = txClass.getMethod(
                        "setBlurRegions",
                        scClass,
                        Array<FloatArray>::class.java
                    )
                    unhooks += XposedBridge.hookMethod(
                        setBlurRegions,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                @Suppress("UNCHECKED_CAST")
                                val rows = param.args[1] as? Array<FloatArray> ?: return
                                if (rows.isEmpty()) return
                                var rawSample = 0f
                                var tunedSample = 0f
                                for (row in rows) {
                                    if (row.isNotEmpty() && row[0] > 0f) {
                                        val raw = row[0]
                                        val tuned = tuneKawaseRadius(raw)
                                        if (rawSample == 0f) {
                                            rawSample = raw
                                            tunedSample = tuned
                                        }
                                        row[0] = tuned
                                    }
                                }
                                if (firstSubmissionLogged.compareAndSet(false, true)) {
                                    XposedBridge.log(
                                        "$TAG [$packageName]: Native setBlurRegions active (regions=${rows.size}, cols=${rows[0].size}, radius=$rawSample->$tunedSample)"
                                    )
                                }
                            }
                        }
                    )

                    runCatching {
                        val setBgBlurRadius = txClass.getMethod(
                            "setBackgroundBlurRadius",
                            scClass,
                            Int::class.javaPrimitiveType
                        )
                        unhooks += XposedBridge.hookMethod(
                            setBgBlurRadius,
                            object : XC_MethodHook() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    val raw = (param.args[1] as? Number)?.toInt() ?: return
                                    if (raw > 0) {
                                        val tuned = tuneKawaseRadius(raw.toFloat()).toInt()
                                        param.args[1] = tuned
                                        if (firstWindowBlurLogged.compareAndSet(false, true)) {
                                            XposedBridge.log(
                                                "$TAG [$packageName]: Native setBackgroundBlurRadius active (radius=$raw->$tuned)"
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }

            FrostedBlurOverlay.install(TAG, packageName, classLoader)?.let { unhooks += it }

            XposedBridge.log("$TAG [$packageName]: One UI 7 Live Blur + HighEnd animations enabled (v1.0.0)")
        } catch (t: Throwable) {
            for (i in unhooks.size - 1 downTo 0) {
                runCatching { unhooks[i].unhook() }
            }
            runCatching { coreFlags?.restore() }
            coreHooksInstalled.set(false)
            XposedBridge.log("$TAG [$packageName]: One UI 7 blur hook setup failed; rolled back: $t")
            XposedBridge.log(t)
        }
    }

    private fun applySystemUiQpRuneFlags(packageName: String, classLoader: ClassLoader) {
        if (!qpRuneApplied.compareAndSet(false, true)) return
        try {
            val qpRuneClass = XposedHelpers.findClassIfExists("com.android.systemui.QpRune", classLoader)
            if (qpRuneClass != null) {
                val qpFlags = RuneFlags(qpRuneClass, QP_RUNE_BLUR_FLAGS)
                qpFlags.apply(TAG, packageName, "QpRune")
            }
        } catch (t: Throwable) {
            qpRuneApplied.set(false)
            XposedBridge.log("$TAG [$packageName]: Failed applying QpRune blur flags: $t")
        }
    }

    private fun hookSemFloatingFeature(packageName: String, classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(CLASS_SEM_FLOATING_FEATURE, classLoader) ?: return
        if (!hookedClasses.add(clazz)) return

        try {
            XposedBridge.hookAllMethods(
                clazz,
                "getBoolean",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = extractKey(param.args) ?: return
                        if (shouldForceFloatingTrue(key)) {
                            logKeyOnce(packageName, "SemFloatingFeature.getBoolean", key, "-> true")
                            param.result = true
                        } else if (isInterestingBlurKey(key)) {
                            logKeyOnce(packageName, "SemFloatingFeature.getBoolean", key, "(passthrough)")
                        }
                    }
                }
            )

            XposedBridge.hookAllMethods(
                clazz,
                "getString",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = extractKey(param.args) ?: return
                        val customString = FLOATING_STRING_OVERRIDES[key]
                        if (customString != null) {
                            logKeyOnce(packageName, "SemFloatingFeature.getString", key, "-> $customString")
                            param.result = customString
                        } else if (shouldForceFloatingTrue(key)) {
                            logKeyOnce(packageName, "SemFloatingFeature.getString", key, "-> TRUE")
                            param.result = "TRUE"
                        } else if (isInterestingBlurKey(key)) {
                            logKeyOnce(packageName, "SemFloatingFeature.getString", key, "(passthrough)")
                        }
                    }
                }
            )

            XposedBridge.log("$TAG: Hooked $CLASS_SEM_FLOATING_FEATURE in $packageName")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed hooking $CLASS_SEM_FLOATING_FEATURE in $packageName: $t")
        }
    }

    private fun hookSemCscFeature(packageName: String, classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(CLASS_SEM_CSC_FEATURE, classLoader) ?: return
        if (!hookedClasses.add(clazz)) return

        try {
            XposedBridge.hookAllMethods(
                clazz,
                "getBoolean",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = extractKey(param.args) ?: return
                        if (shouldForceCscTrue(key)) {
                            logKeyOnce(packageName, "SemCscFeature.getBoolean", key, "-> true")
                            param.result = true
                        } else if (isInterestingBlurKey(key)) {
                            logKeyOnce(packageName, "SemCscFeature.getBoolean", key, "(passthrough)")
                        }
                    }
                }
            )

            XposedBridge.hookAllMethods(
                clazz,
                "getString",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = extractKey(param.args) ?: return
                        if (shouldForceCscTrue(key)) {
                            logKeyOnce(packageName, "SemCscFeature.getString", key, "-> TRUE")
                            param.result = "TRUE"
                        } else if (isInterestingBlurKey(key)) {
                            logKeyOnce(packageName, "SemCscFeature.getString", key, "(passthrough)")
                        }
                    }
                }
            )

            XposedBridge.log("$TAG: Hooked $CLASS_SEM_CSC_FEATURE in $packageName")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed hooking $CLASS_SEM_CSC_FEATURE in $packageName: $t")
        }
    }

    private fun hookSystemProperties(packageName: String, classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(CLASS_SYSTEM_PROPERTIES, classLoader) ?: return
        if (!hookedClasses.add(clazz)) return

        try {
            XposedBridge.hookAllMethods(
                clazz,
                "getBoolean",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = extractKey(param.args) ?: return
                        val override = SYSPROP_BOOL_OVERRIDES[key] ?: return
                        logKeyOnce(packageName, "SystemProperties.getBoolean", key, "-> $override")
                        param.result = override
                    }
                }
            )

            XposedBridge.hookAllMethods(
                clazz,
                "getInt",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = extractKey(param.args) ?: return
                        val override = SYSPROP_INT_OVERRIDES[key] ?: return
                        logKeyOnce(packageName, "SystemProperties.getInt", key, "-> $override")
                        param.result = override
                    }
                }
            )

            XposedBridge.hookAllMethods(
                clazz,
                "get",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = extractKey(param.args) ?: return
                        val override = SYSPROP_STRING_OVERRIDES[key] ?: return
                        logKeyOnce(packageName, "SystemProperties.get", key, "-> $override")
                        param.result = override
                    }
                }
            )

            XposedBridge.log("$TAG: Hooked $CLASS_SYSTEM_PROPERTIES in $packageName")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed hooking $CLASS_SYSTEM_PROPERTIES in $packageName: $t")
        }
    }

    private fun hookCrossWindowBlurListeners(packageName: String, classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(CLASS_CROSS_WINDOW_BLUR_LISTENERS, classLoader) ?: return
        if (!hookedClasses.add(clazz)) return

        try {
            runCatching {
                XposedHelpers.setStaticBooleanField(clazz, "CROSS_WINDOW_BLUR_SUPPORTED", true)
            }

            XposedBridge.hookAllMethods(
                clazz,
                "isCrossWindowBlurEnabled",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                }
            )

            XposedBridge.log("$TAG: Hooked $CLASS_CROSS_WINDOW_BLUR_LISTENERS in $packageName")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed hooking $CLASS_CROSS_WINDOW_BLUR_LISTENERS in $packageName: $t")
        }
    }

    private fun hookActivityManager(packageName: String, classLoader: ClassLoader) {
        val clazz = XposedHelpers.findClassIfExists(CLASS_ACTIVITY_MANAGER, classLoader) ?: return
        if (!hookedClasses.add(clazz)) return

        try {
            XposedBridge.hookAllMethods(
                clazz,
                "isHighEndGfx",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                }
            )

            XposedBridge.log("$TAG: Hooked $CLASS_ACTIVITY_MANAGER in $packageName")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed hooking $CLASS_ACTIVITY_MANAGER in $packageName: $t")
        }
    }

    private fun extractKey(args: Array<Any?>?): String? {
        if (args == null) return null
        for (arg in args) {
            if (arg is String) {
                return arg
            }
        }
        return null
    }

    private fun logKeyOnce(packageName: String, source: String, key: String, detail: String) {
        val token = "$packageName|$source|$key"
        if (loggedKeys.add(token)) {
            XposedBridge.log("$TAG [$packageName]: $source($key) $detail")
        }
    }

    private fun isInterestingBlurKey(key: String): Boolean {
        val upper = key.uppercase()
        return upper.contains("BLUR") ||
            upper.contains("3D_SURFACE") ||
            upper.contains("HIGH_END") ||
            upper.contains("GRAPHICS_SUPPORT")
    }

    private fun shouldForceFloatingTrue(key: String): Boolean {
        if (key in FLOATING_FORCE_TRUE_KEYS) return true

        val upper = key.uppercase()
        if (EXCLUDED_SUBSTRINGS.any { upper.contains(it) }) return false

        if (upper.startsWith("SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_") &&
            (upper.contains("BLUR") || upper.contains("3D_SURFACE_TRANSITION") || upper.contains("HIGH_END"))
        ) {
            return true
        }

        if (upper.startsWith("SEC_FLOATING_FEATURE_") &&
            upper.contains("_SUPPORT_") &&
            (upper.contains("PARTIAL_BLUR") ||
                upper.contains("LIVE_BLUR") ||
                upper.contains("REALTIME_BLUR") ||
                upper.contains("GPU_BLUR") ||
                upper.contains("3D_SURFACE_TRANSITION") ||
                upper.contains("HIGH_END_UX"))
        ) {
            return true
        }

        return false
    }

    private fun shouldForceCscTrue(key: String): Boolean {
        if (key in CSC_FORCE_TRUE_KEYS) return true

        val upper = key.uppercase()
        if (EXCLUDED_SUBSTRINGS.any { upper.contains(it) }) return false

        if (upper.startsWith("CSCFEATURE_") &&
            upper.contains("SUPPORT") &&
            (upper.contains("BLUR") ||
                upper.contains("3DSURFACETRANSITION") ||
                upper.contains("3D_SURFACE_TRANSITION") ||
                upper.contains("HIGHENDUX") ||
                upper.contains("HIGH_END_UX"))
        ) {
            return true
        }

        return false
    }

    companion object {
        private const val TAG = "TabS9FELiveBlur"
        private const val CLASS_SEM_FLOATING_FEATURE = "com.samsung.android.feature.SemFloatingFeature"
        private const val CLASS_SEM_CSC_FEATURE = "com.samsung.android.feature.SemCscFeature"
        private const val CLASS_SYSTEM_PROPERTIES = "android.os.SystemProperties"
        private const val CLASS_CROSS_WINDOW_BLUR_LISTENERS = "android.view.CrossWindowBlurListeners"
        private const val CLASS_ACTIVITY_MANAGER = "android.app.ActivityManager"

        private val hookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
        private val loggedKeys = ConcurrentHashMap.newKeySet<String>()
        private val coreHooksInstalled = AtomicBoolean(false)
        private val qpRuneApplied = AtomicBoolean(false)
        private val firstSubmissionLogged = AtomicBoolean(false)
        private val firstWindowBlurLogged = AtomicBoolean(false)
        private val firstSemBlurLogged = AtomicBoolean(false)

        private fun tuneKawaseRadius(rawRadius: Float): Float {
            if (rawRadius <= 0f) return 0f
            return if (rawRadius <= 80f) {
                rawRadius
            } else {
                kotlin.math.min(150f, 80f + (rawRadius - 80f) * 0.35f)
            }
        }

        private val CORE_RUNE_BLUR_FLAGS = linkedMapOf(
            "FW_WINDOW_BLUR_SUPPORTED" to true,
            "FW_STACKED_BLUR_SUPPORTED" to true,
            "FW_SUPPORT_VIEW_BLUR" to true,
            "FW_RESPECT_LIGHT_APPEARANCE_OF_BLURRING_WINDOW" to true,
            "FW_SCREENSHOT_CONTAINS_BLUR_LAYERS" to true
        )

        private val QP_RUNE_BLUR_FLAGS = linkedMapOf(
            "QUICK_PANEL_BLUR_DEFAULT" to true,
            "QUICK_PANEL_BLUR_MASSIVE" to false
        )

        private val EXCLUDED_SUBSTRINGS = setOf(
            "DISABLE",
            "LOW_END",
            "LOWEND",
            "LEGACY",
            "CAPTURED_BLUR"
        )

        private val SYSPROP_BOOL_OVERRIDES = mapOf(
            "ro.surface_flinger.supports_background_blur" to true,
            "ro.sf.blurs_are_expensive" to false,
            "persist.sys.sf.disable_blurs" to false,
            "ro.launcher.blur.appLaunch" to true
        )

        private val SYSPROP_INT_OVERRIDES = mapOf(
            "ro.surface_flinger.supports_background_blur" to 1,
            "ro.sf.blurs_are_expensive" to 0,
            "persist.sys.sf.disable_blurs" to 0,
            "ro.launcher.blur.appLaunch" to 1
        )

        private val SYSPROP_STRING_OVERRIDES = mapOf(
            "ro.surface_flinger.supports_background_blur" to "1",
            "ro.sf.blurs_are_expensive" to "0",
            "persist.sys.sf.disable_blurs" to "0",
            "ro.launcher.blur.appLaunch" to "1"
        )

        private val FLOATING_STRING_OVERRIDES = mapOf(
            "SEC_FLOATING_FEATURE_LAUNCHER_CONFIG_ANIMATION_TYPE" to "HighEnd",
            "SEC_FLOATING_FEATURE_COMMON_CONFIG_ANIMATION_TYPE" to "HighEnd",
            "SEC_FLOATING_FEATURE_SYSTEMUI_CONFIG_ANIMATION_TYPE" to "HighEnd"
        )

        private val FLOATING_FORCE_TRUE_KEYS = setOf(
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_PARTIAL_BLUR",
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_3D_SURFACE_TRANSITION_FLAG",
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_REALTIME_BLUR",
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_LIVE_BLUR",
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_GPU_BLUR",
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_BLUR",
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_HIGH_END",
            "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_HIGH_END_UX",
            "SEC_FLOATING_FEATURE_COMMON_SUPPORT_HIGH_END_UX",
            "SEC_FLOATING_FEATURE_COMMON_CONFIG_HIGH_END",
            "SEC_FLOATING_FEATURE_COMMON_SUPPORT_HIGH_END_ANIMATION",
            "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_HIGH_END_ANIMATION",
            "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_WALLPAPER_BLUR",
            "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_WALLPAPER_ZOOM",
            "SEC_FLOATING_FEATURE_SYSTEMUI_SUPPORT_HIGH_END_ANIMATION",
            "SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_HIGH_END_ANIMATION",
            "SEC_FLOATING_FEATURE_SYSTEMUI_SUPPORT_BLUR",
            "SEC_FLOATING_FEATURE_SYSTEMUI_SUPPORT_LIVE_BLUR",
            "SEC_FLOATING_FEATURE_SYSTEMUI_SUPPORT_PARTIAL_BLUR",
            "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_BLUR",
            "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_LIVE_BLUR",
            "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_PARTIAL_BLUR",
            "SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_BLUR",
            "SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_REALTIME_BLUR",
            "SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_PARTIAL_BLUR"
        )

        private val CSC_FORCE_TRUE_KEYS = setOf(
            "CscFeature_Common_SupportBlur",
            "CscFeature_Common_SupportLiveBlur",
            "CscFeature_Common_SupportPartialBlur",
            "CscFeature_Common_SupportHighEndUx",
            "CscFeature_Common_SupportHighEndGraphics",
            "CscFeature_Graphics_SupportPartialBlur",
            "CscFeature_Graphics_SupportLiveBlur",
            "CscFeature_Graphics_Support3DSurfaceTransition",
            "CscFeature_SystemUI_SupportBlur",
            "CscFeature_SystemUI_SupportLiveBlur",
            "CscFeature_SystemUI_SupportPartialBlur",
            "CscFeature_Launcher_SupportBlur",
            "CscFeature_Launcher_SupportLiveBlur"
        )
    }
}
