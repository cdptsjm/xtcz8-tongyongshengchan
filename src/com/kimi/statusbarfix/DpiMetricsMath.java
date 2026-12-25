package com.kimi.statusbarfix;

/** Pure calculations used by the App Settings DPI compatibility layer. */
final class DpiMetricsMath {
    private static final int PIXEL_TOLERANCE = 2;
    private static final float DENSITY_DEFAULT = 160.0f;

    private DpiMetricsMath() {
    }

    /**
     * App Settings changes densityDpi without changing screenWidthDp/screenHeightDp.
     * Repair only apps whose per-app density differs from the system density and whose
     * resulting pixel bounds no longer cover the real display.
     */
    static boolean needsRepair(int physicalWidth, int physicalHeight,
            int appDensityDpi, int systemDensityDpi,
            int reportedWidthPixels, int reportedHeightPixels) {
        if (physicalWidth <= 0 || physicalHeight <= 0) return false;
        if (appDensityDpi <= 0 || systemDensityDpi <= 0) return false;
        if (appDensityDpi == systemDensityDpi) return false;
        return Math.abs(reportedWidthPixels - physicalWidth) > PIXEL_TOLERANCE
                || Math.abs(reportedHeightPixels - physicalHeight) > PIXEL_TOLERANCE;
    }

    /**
     * Keep the app's chosen density while expressing the physical display in that
     * density's dp coordinate space. Returns {widthDp, heightDp, smallestWidthDp}.
     */
    static int[] targetScreenDp(int physicalWidth, int physicalHeight, int appDensityDpi) {
        if (physicalWidth <= 0 || physicalHeight <= 0 || appDensityDpi <= 0) {
            throw new IllegalArgumentException("invalid screen metrics");
        }
        float density = appDensityDpi / DENSITY_DEFAULT;
        int widthDp = Math.max(1, (int) (physicalWidth / density + 0.5f));
        int heightDp = Math.max(1, (int) (physicalHeight / density + 0.5f));
        return new int[]{widthDp, heightDp, Math.min(widthDp, heightDp)};
    }

    /** Pixel bounds an app derives from its Configuration at its chosen density. */
    static int[] pixelBoundsFromDp(int widthDp, int heightDp, int densityDpi) {
        float density = densityDpi / DENSITY_DEFAULT;
        return new int[]{
                Math.round(widthDp * density),
                Math.round(heightDp * density)
        };
    }
}
