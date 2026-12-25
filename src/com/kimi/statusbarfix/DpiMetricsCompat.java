package com.kimi.statusbarfix;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.provider.Settings;
import android.util.DisplayMetrics;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Compatibility layer for App Settings' per-app "dpi" preference.
 *
 * App Settings applies a lower densityDpi through createConfigurationContext() but leaves
 * screenWidthDp/screenHeightDp at the native 320dpi values. On this 320x360 device that
 * makes an app's DisplayMetrics say e.g. 120x124px at 120dpi, so Dialog/Popup windows are
 * measured into a tiny Surface and their content is clipped. This hook keeps the chosen
 * densityDpi and repairs only the dp bounds so they still map to the real 320x360px panel.
 */
final class DpiMetricsCompat {
    private static final String TAG = "Z8StatusBarFix.DpiMetrics";
    /** Set to 0 and restart the app process to disable the compatibility layer. */
    private static final String KEY_ENABLED = "z8sbf_dpi_metrics_fix";
    private static final float DENSITY_DEFAULT = 160.0f;

    private static volatile int sEnabled = -1;
    private static volatile boolean sNormalizedLogged;
    private static volatile boolean sErrorLogged;

    private DpiMetricsCompat() {
    }

    static void install(XC_LoadPackage.LoadPackageParam lp) {
        if (lp == null || lp.packageName == null) return;
        final String pkg = lp.packageName;
        // Never touch system_server, SystemUI, or this module's own process.
        if ("android".equals(pkg) || "com.android.systemui".equals(pkg)
                || "com.kimi.statusbarfix".equals(pkg)) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod("android.content.ContextWrapper", lp.classLoader,
                    "attachBaseContext", Context.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof Context)) return;
                                Context context = (Context) param.thisObject;
                                if (!enabled(context)) return;
                                normalize(context, pkg);
                            } catch (Throwable t) {
                                if (!sErrorLogged) {
                                    sErrorLogged = true;
                                    XposedBridge.log(TAG + ": normalize failed (" + pkg + "): " + t);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook install failed (" + pkg + "): " + t);
        }
    }

    private static boolean enabled(Context context) {
        int enabled = sEnabled;
        if (enabled >= 0) return enabled != 0;
        try {
            enabled = Settings.Global.getInt(context.getContentResolver(), KEY_ENABLED, 1);
        } catch (Throwable ignored) {
            enabled = 1;
        }
        sEnabled = enabled;
        return enabled != 0;
    }

    private static void normalize(Context context, String pkg) {
        Resources resources = context.getResources();
        if (resources == null) return;
        Configuration config = resources.getConfiguration();
        DisplayMetrics display = resources.getDisplayMetrics();
        DisplayMetrics systemDisplay = Resources.getSystem().getDisplayMetrics();
        if (config == null || display == null || systemDisplay == null) return;

        final int oldWidthPixels = display.widthPixels;
        final int oldHeightPixels = display.heightPixels;
        final int appDensityDpi = config.densityDpi;
        final int systemDensityDpi = systemDisplay.densityDpi;
        final int physicalWidth = systemDisplay.widthPixels;
        final int physicalHeight = systemDisplay.heightPixels;

        if (!DpiMetricsMath.needsRepair(physicalWidth, physicalHeight,
                appDensityDpi, systemDensityDpi, oldWidthPixels, oldHeightPixels)) {
            return;
        }

        final int[] targetDp = DpiMetricsMath.targetScreenDp(
                physicalWidth, physicalHeight, appDensityDpi);
        final float density = appDensityDpi / DENSITY_DEFAULT;

        Configuration fixedConfig = new Configuration(config);
        fixedConfig.densityDpi = appDensityDpi;
        fixedConfig.screenWidthDp = targetDp[0];
        fixedConfig.screenHeightDp = targetDp[1];
        fixedConfig.smallestScreenWidthDp = targetDp[2];

        DisplayMetrics fixedDisplay = new DisplayMetrics();
        fixedDisplay.setTo(display);
        fixedDisplay.densityDpi = appDensityDpi;
        fixedDisplay.density = density;
        float fontScale = fixedConfig.fontScale > 0f ? fixedConfig.fontScale : 1f;
        fixedDisplay.scaledDensity = density * fontScale;
        fixedDisplay.widthPixels = physicalWidth;
        fixedDisplay.heightPixels = physicalHeight;

        boolean updateRejected = false;
        try {
            resources.updateConfiguration(fixedConfig, fixedDisplay);
        } catch (Throwable t) {
            updateRejected = true;
        }

        // Some ROMs sanitize Resources.updateConfiguration() and rebuild the metrics from
        // the old display. Force the already-calculated consistent values back in that case.
        DisplayMetrics actual = resources.getDisplayMetrics();
        Configuration actualConfig = resources.getConfiguration();
        if (actual == null || actualConfig == null) return;
        if (updateRejected || Math.abs(actual.widthPixels - physicalWidth) > 2
                || Math.abs(actual.heightPixels - physicalHeight) > 2
                || actual.densityDpi != appDensityDpi) {
            actual.densityDpi = appDensityDpi;
            actual.density = density;
            actual.scaledDensity = density * fontScale;
            actual.widthPixels = physicalWidth;
            actual.heightPixels = physicalHeight;
            actualConfig.densityDpi = appDensityDpi;
            actualConfig.screenWidthDp = targetDp[0];
            actualConfig.screenHeightDp = targetDp[1];
            actualConfig.smallestScreenWidthDp = targetDp[2];
        }

        if (!sNormalizedLogged) {
            sNormalizedLogged = true;
            actual = resources.getDisplayMetrics();
            actualConfig = resources.getConfiguration();
            XposedBridge.log(TAG + ": fixed " + pkg + " dpi=" + appDensityDpi
                    + " px=" + oldWidthPixels + "x" + oldHeightPixels
                    + " -> " + actual.widthPixels + "x" + actual.heightPixels
                    + " dp=" + actualConfig.screenWidthDp + "x" + actualConfig.screenHeightDp
                    + " sw=" + actualConfig.smallestScreenWidthDp
                    + " density=" + actual.density);
        }
    }
}
