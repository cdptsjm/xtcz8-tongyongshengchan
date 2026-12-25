package com.kimi.statusbarfix;

/** Plain-JVM checks for the DPI compensation calculations (no Android runtime needed). */
public final class DpiMetricsMathTest {
    private static int sChecks;

    public static void main(String[] args) {
        check(Math.abs(roundedPx(427, 120) - 320) <= 1, "120dpi width dp");
        check(Math.abs(roundedPx(480, 120) - 360) <= 1, "120dpi height dp");
        expectDp(120, 427, 480, 427);
        expectDp(160, 320, 360, 320);
        expectDp(240, 213, 240, 213);
        expectDp(200, 256, 288, 256);
        expectDp(480, 107, 120, 107);

        check(DpiMetricsMath.needsRepair(320, 360, 120, 320, 120, 124),
                "App Settings 120dpi context must be repaired");
        check(DpiMetricsMath.needsRepair(320, 360, 240, 320, 240, 248),
                "other manually chosen dpi must be repaired");
        check(!DpiMetricsMath.needsRepair(320, 360, 120, 320, 320, 360),
                "already normalized context must be idempotent");
        check(!DpiMetricsMath.needsRepair(320, 360, 320, 320, 120, 124),
                "system-density app must not be touched");
        check(!DpiMetricsMath.needsRepair(0, 360, 120, 320, 120, 124),
                "invalid display must be ignored");
        int[] bad = DpiMetricsMath.pixelBoundsFromDp(160, 165, 120);
        check(bad[0] == 120 && bad[1] == 124, "160x165dp at 120dpi is 120x124px");
        check(DpiMetricsMath.needsRepair(320, 360, 120, 320, bad[0], bad[1]),
                "DisplayMetrics px can be correct while Configuration dp bounds are wrong");
        int[] good = DpiMetricsMath.pixelBoundsFromDp(427, 480, 120);
        check(good[0] == 320 && good[1] == 360, "427x480dp at 120dpi is 320x360px");
        check(!DpiMetricsMath.needsRepair(320, 360, 120, 320, good[0], good[1]),
                "repaired Configuration bounds must be idempotent");
        System.out.println("DpiMetricsMathTest: PASS (" + sChecks + " checks)");
    }

    private static int roundedPx(int dp, int dpi) {
        return Math.round(dp * (dpi / 160.0f));
    }

    private static void expectDp(int dpi, int widthDp, int heightDp, int smallestDp) {
        int[] actual = DpiMetricsMath.targetScreenDp(320, 360, dpi);
        check(actual[0] == widthDp, dpi + "dpi widthDp expected " + widthDp + " got " + actual[0]);
        check(actual[1] == heightDp, dpi + "dpi heightDp expected " + heightDp + " got " + actual[1]);
        check(actual[2] == smallestDp,
                dpi + "dpi smallestWidthDp expected " + smallestDp + " got " + actual[2]);
    }

    private static void check(boolean condition, String message) {
        sChecks++;
        if (!condition) throw new AssertionError(message);
    }
}
