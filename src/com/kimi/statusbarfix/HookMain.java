package com.kimi.statusbarfix;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Date;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Z8 状态栏修复模块 v2.9
 *
 * 功能:
 * 1. 修复 XTC Z8 状态栏窗口高度为 0、被沉浸式策略隐藏的问题;
 * 2. 向空的状态栏视图注入内容(时钟 + 电量);
 * 3. 默认隐藏状态栏(仅保留 8px 触发条), 从顶部下滑唤出, 再次下滑展开控制中心,
 *    闲置数秒或上滑自动隐藏;
 * 4. 设置项存于 Settings.Global, 由模块设置界面控制, SystemUI 侧实时生效。
 *
 * v2.9: 面板不再整体缩放(保持原始尺寸), 改为压缩面板内组件的上下间距(默认 30%),
 *       让底部那排开关完整显示; 黑色遮罩仍铺满全屏。
 *
 * v2.8: WindowState.hideLw 在本 ROM 返回 boolean, 旧代码 setResult(null) 会让 YAHFA
 *       返回时拆箱 null 抛 NPE, 打断 WMS performSurfacePlacement, 表现为整机卡顿。
 *       改为按返回类型给值, 并且 callback 绝不让异常穿出。
 */
public class HookMain implements IXposedHookLoadPackage {

    private static final String TAG = "Z8StatusBarFix";

    /** 设置键: 1=默认隐藏下滑唤出, 0=常驻显示 */
    public static final String KEY_PEEK = "z8sbf_peek_statusbar";
    /** 设置键: 1=屏蔽小天才下拉控制中心 */
    public static final String KEY_BLOCK_XTC = "z8sbf_block_xtc_pulldown";
    /** 设置键: 面板内组件上下间距压缩百分比(0~100, 默认 30) */
    public static final String KEY_GAP_PERCENT = "z8sbf_gap_percent";
    /** 设置键: 快捷开关两排之间的行高百分比(50~100, 默认 80) */
    public static final String KEY_ROW_PERCENT = "z8sbf_row_percent";
    /** 设置键: 1=桌面用 XTC 下拉唤出原生控制中心(默认开) */
    public static final String KEY_LAUNCHER_NATIVE = "z8sbf_launcher_native";
    /** 设置键: 顶条(触发条)高度, 8~16px, 默认 8 */
    public static final String KEY_TRIGGER_HEIGHT = "z8sbf_trigger_height";
    /** 内部状态: 桌面是否在前台(由 launcher 进程写入) */
    public static final String KEY_LAUNCHER_FG = "z8sbf_launcher_fg";
    /** 设置键: 1=启用左侧返回手势(默认开) */
    public static final String KEY_BACK_GESTURE = "z8sbf_back_gesture";
    /** 设置键: 左侧返回手势触摸条宽度, 4~16px, 默认 12 */
    public static final String KEY_BACK_WIDTH = "z8sbf_back_width";

    private static final int DEFAULT_BACK_WIDTH = 12;
    private static final int BACK_EDGE_MIN = 4;
    private static final int BACK_EDGE_MAX = 16;
    /** 触发返回的横向距离(px), 约为屏幕宽度的 1/4 */
    private static final int BACK_TRIGGER_PX = 72;

    private static final int DEFAULT_GAP_PERCENT = 30;
    private static final int DEFAULT_ROW_PERCENT = 80;

    // SYSTEM_UI_FLAG_FULLSCREEN | IMMERSIVE | IMMERSIVE_STICKY
    private static final int HIDE_FLAGS = 0x00000004 | 0x00000800 | 0x00001000;
    /** android:attr/colorAccent —— 该 ROM 主题里解析不出具体颜色 */
    private static final int COLOR_ACCENT_ATTR = 0x01010435;
    private static final int ACCENT_FALLBACK = 0xFF4FC3F7;

    static final int BAR_HEIGHT_PX = 48;   // 对齐 24dp @ 320dpi
    static final int TRIGGER_HEIGHT_PX = 8; // 隐藏时保留的触发条高度
    static final long AUTO_HIDE_MS = 4000;
    private static final float CLOCK_TEXT_PX = 24f;
    private static final float BATT_TEXT_PX = 22f;

    static PeekController sController;
    /** 状态栏窗口根视图, 供 updateViewLayout hook 精确匹配 */
    static volatile View sStatusBarRoot;
    /** 面板内容容器(notification_panel), 用于压缩组件间距 */
    private static volatile View sNotificationPanel;
    /** hideLw 拦截计数(诊断用) */
    private static int sHideLwHits;
    /** launcher 侧 FrameViewGroup 实例, 用于"屏蔽下拉"开关即时生效 */
    private static volatile WeakReference<Object> sFrameViewGroup =
            new WeakReference<Object>(null);
    private static volatile boolean sBlockObserverReady;
    private static volatile Context sLauncherCtx;
    private static volatile Object sContactsAdapter;
    private static volatile Object sPageAdapter;
    private static volatile java.lang.reflect.Field sPageListField;
    private static volatile java.lang.reflect.Field sBiiField;

    private static final java.util.Set<String> sSystemNumbers =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    private static final java.util.Map<String, String> sNameToNumber =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, String>());
    private static volatile boolean sEditMode;
    private static volatile ClassLoader sLauncherCl;
    private static volatile String sAnrPn;
    private static volatile boolean sWatchdogFired;
    private static volatile boolean sContactsObserverOn;
    private static volatile Object sAppendActivity;
    /** 记录每个 View 的原始上下间距, 便于反复调整/还原 */
    private static final WeakHashMap<View, int[]> sSpacingOrigins =
            new WeakHashMap<View, int[]>();
    private static volatile int sGapPercent = DEFAULT_GAP_PERCENT;
    private static volatile int sRowPercent = DEFAULT_ROW_PERCENT;
    /** 顶条高度(8~16px) */
    private static volatile int sTriggerHeight = TRIGGER_HEIGHT_PX;
    /** 桌面用 XTC 下拉唤出原生控制中心 */
    private static volatile boolean sLauncherNative = true;
    /** 桌面是否在前台 */
    private static volatile boolean sLauncherForeground;
    /** 上次由桌面下拉触发面板的时间(去抖) */
    private static volatile long sLastLauncherExpand;
    /** 开关分页容器(ViewPager)的原始高度, 用于按百分比压缩行高 */
    private static int sPagerOrigHeight;
    /** layout/qs_detail_item 的资源 id(用于崩溃兜底) */
    private static int sQsDetailItemLayout;
    /** invokeOriginalMethod 不可用时降级 */
    private static volatile boolean sInvokeOriginalBroken;
    /** TypedArray 兜底不可用时降级 */
    private static volatile boolean sTypedArrayBroken;
    /** Settings 侧 invokeOriginalMethod 不可用时降级 */
    private static volatile boolean sSettingsInvokeBroken;
    /** 长按电源键改为原生电源菜单 */
    private static volatile boolean sPowerMenuRedirect = true;
    /** 是否已成功把 mLongPressOnPowerBehavior 改成 GLOBAL_ACTIONS */
    private static volatile boolean sPowerBehaviorSet;
    /** 音量面板(自绘 overlay) */
    private static volatile View sVolumePanel;
    private static volatile ProgressBar sVolumeBar;
    private static volatile TextView sVolumePct;
    private static volatile TextView sVolumeLabel;
    private static volatile Handler sVolumeHandler;
    private static volatile Runnable sHideVolume;
    /** 顶部中间下拉手柄(独立 overlay) */
    private static volatile View sHandleView;
    private static volatile boolean sHandleOk;
    /** 左侧返回手势 */
    private static volatile View sBackStrip;
    private static volatile android.widget.FrameLayout sBackArrow;
    private static volatile WindowManager.LayoutParams sBackArrowLp;
    private static volatile WindowManager sBackWm;
    private static volatile Context sSysuiCtx;
    private static volatile int sBackWidthPx = DEFAULT_BACK_WIDTH;
    private static volatile boolean sBackEnabled = true;
    private static volatile boolean sBackInstalled;
    /** 其它进程用的设置缓存(3 秒 TTL) */
    private static final String ACTION_BACK = "com.kimi.statusbarfix.BACK";
    private static final String ACTION_TOP_SWIPE = "com.kimi.statusbarfix.TOP_SWIPE";
    /** 设置键: 1=手势导航(默认开) */
    public static final String KEY_GESTURE_NAV = "z8sbf_gesture_nav";
    /** 设置键: 底部手势条高度 12~24px */
    public static final String KEY_NAV_HEIGHT = "z8sbf_nav_height";
    /** 设置键: 导航模式 0=手势 1=三键(默认手势) */
    public static final String KEY_NAV_MODE = "z8sbf_nav_mode";
    /** 设置键: 底部手势提示条长度, 占屏宽百分比 40~80 */
    public static final String KEY_HINT_WIDTH = "z8sbf_hint_width";
    /** 设置键: 返回键修复 1=系统层注入 BACK 键, 0=应用广播 */
    public static final String KEY_BACK_FIX = "z8sbf_back_fix";
    /** 设置键: 显示导航提示线 1=显示 0=隐藏 */
    public static final String KEY_HINT_SHOW = "z8sbf_hint_show";
    /** 设置键: 移除桌面小组件/消息页 1=移除 */
    /** 设置键: 隐藏联系人/表盘/应用以外的桌面页面 */
    public static final String KEY_HIDE_OTHER_PAGES = "z8sbf_hide_other_pages";
    /** 设置键: 全局伪装已登录 */
    public static final String KEY_FAKE_LOGIN = "z8sbf_fake_login";
    /** 设置键: 联系人页使用系统通讯录 */
    public static final String KEY_SYSTEM_CONTACTS = "z8sbf_system_contacts";
    /** 内部状态: 状态栏是否处于显示(48px)状态, 供稳定 insets 使用 */
    public static final String KEY_BAR_SHOWN = "z8sbf_bar_shown";
    /** 表盘文字颜色 */
    public static final String KEY_FACE_COLOR = "z8sbf_face_color";
    /** 是否显示桌面表盘文字 */
    public static final String KEY_FACE_SHOW = "z8sbf_face_show";
    public static final String KEY_PAGE_TRANSPARENT = "z8sbf_page_transparent";
    /** 禁用 IM 推送服务(PushService/InnerService) */
    public static final String KEY_DISABLE_PUSH = "z8sbf_disable_push";
    /** 开机 stopped 进程看门狗 */
    public static final String KEY_BOOT_WATCHDOG = "z8sbf_boot_watchdog";
    public static final int FACE_COLOR_DEFAULT = 0xFF0078D7;
    static final String FACE_TAG = "z8sbf_face_tag";
    private static volatile java.lang.ref.WeakReference<Object> sTopActivity;
    private static volatile boolean sBackReceiverRegistered;
    private static volatile int sBackOnCache = -1;
    private static volatile long sBackOnAt;
    /** 面板展开期间暂停"隐藏态强制 0 高度", 否则会卡住展开动画 */
    private static volatile long sForceSuspendUntil;
    /** 顶部下滑唤起后, 短暂忽略状态栏自身的触摸(避免同一次手势把面板也展开) */
    private static volatile long sSuppressBarGestureUntil;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        // 所有进程: 返回手势相关(屏蔽 SwipeDismissLayout + BACK 广播接收)
        hookSwipeDismiss(lp);
        hookAllAppsBack(lp);
        // 保留 App Settings 的每应用 DPI，但修正其遗留的 screenWidthDp/HeightDp，
        // 否则 Dialog/Popup 会按错误的小窗口像素尺寸创建并被裁剪。
        try { DpiMetricsCompat.install(lp); } catch (Throwable ignored) { }
        try { hookShortcutStub(lp); } catch (Throwable ignored) { }
        try { hookDisableKeyguardGlobal(lp); } catch (Throwable ignored) { }
        try {
            if (lp.packageName != null && lp.packageName.startsWith("com.xtc")) {
                hookXtcTimeoutWrites(lp);
            }
        } catch (Throwable ignored) {
        }
        // 目标包专属逻辑
        if ("android".equals(lp.packageName)) {
            hookSystemServer(lp);
        } else if ("com.android.systemui".equals(lp.packageName)) {
            hookSystemUI(lp);
        } else if ("com.xtc.i3launcher".equals(lp.packageName)) {
            hookLauncher(lp);
        } else if ("com.android.settings".equals(lp.packageName)) {
            hookSettings(lp);
            hookSettingsDialogs(lp);
        } else if ("com.microsoft.rdc.android".equals(lp.packageName)) {
            XposedBridge.log(TAG + ": rdp branch entered");
            hookAccountStub(lp, "rdp");        } else if ("com.google.android.apps.fitness".equals(lp.packageName)) {
            hookFitness(lp);        } else if ("amirz.rootless.nexuslauncher".equals(lp.packageName)) {
            // 兼容: Pixel Launcher 的 AppSearchProvider 在小屏上创建 0 尺寸位图崩溃
            try {
                Class<?> asp = XposedHelpers.findClass(
                        "com.google.android.apps.nexuslauncher.search.AppSearchProvider",
                        lp.classLoader);
                XposedHelpers.findAndHookMethod(asp, "onCreate",
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.setResult(Boolean.TRUE);
                                XposedBridge.log(TAG + ": AppSearchProvider.onCreate skipped");
                            }
                        });
                XposedBridge.log(TAG + ": nexus launcher provider guard installed");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": nexus provider guard failed: " + t);
            }        } else if ("com.deepseek.chat".equals(lp.packageName)) {
            hookDeepSeek(lp);
        } else if ("com.android.packageinstaller".equals(lp.packageName)) {
        } else if ("org.lineageos.lineagesettings".equals(lp.packageName)) {
            hookSettingsDialogs(lp);
            hookPackageInstaller(lp);
        } else if ("com.google.android.deskclock".equals(lp.packageName)) {
            hookDeskClock(lp);
        } else if ("com.android.chrome".equals(lp.packageName)) {
            hookChrome(lp);
        }
    }

    /** Google Fit: 系统无 AccountManagerService, 提供空账号桩并跳过账号监听注册 */
    private void hookFitness(XC_LoadPackage.LoadPackageParam lp) {
        try {
            final Class<?> iface = Class.forName("android.accounts.IAccountManager", false, lp.classLoader);
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    lp.classLoader, new Class<?>[]{iface},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                            Class<?> rt = m.getReturnType();
                            if (rt == void.class) return null;
                            if (rt == boolean.class) return false;
                            if (rt == int.class) return 0;
                            if (rt == long.class) return 0L;
                            if (rt.isArray()) {
                                return java.lang.reflect.Array.newInstance(rt.getComponentType(), 0);
                            }
                            if (java.util.List.class.isAssignableFrom(rt)) {
                                return new java.util.ArrayList<Object>();
                            }
                            return null;
                        }
                    });
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", lp.classLoader,
                    "getSystemService", String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!"account".equals(String.valueOf(param.args[0]))) return;
                                Object r = param.getResult();
                                if (r != null) return;
                                Class<?> amc = Class.forName("android.accounts.AccountManager",
                                        false, lp.classLoader);
                                for (java.lang.reflect.Constructor<?> ctor : amc.getDeclaredConstructors()) {
                                    Class<?>[] pt = ctor.getParameterTypes();
                                    if (pt.length >= 2 && pt[0] == android.content.Context.class) {
                                        ctor.setAccessible(true);
                                        Object[] args = new Object[pt.length];
                                        args[0] = param.thisObject instanceof android.content.Context
                                                ? param.thisObject
                                                : Class.forName("android.app.AndroidAppHelper")
                                                        .getMethod("currentApplication").invoke(null);
                                        args[1] = proxy;
                                        for (int i = 2; i < pt.length; i++) args[i] = null;
                                        param.setResult(ctor.newInstance(args));
                                        XposedBridge.log(TAG + ": fitness stub AccountManager created");
                                        return;
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": fitness account stub installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fitness stub failed: " + t);
        }
        try {
            Class<?> efk = XposedHelpers.findClass("efk", lp.classLoader);
            int n = 0;
            for (final java.lang.reflect.Method m : efk.getDeclaredMethods()) {
                if (!"b".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 0) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": fitness efk.b hooks x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fitness efk hook failed: " + t);
        }
    }
    /** 系统无 AccountManagerService: 提供空账号桩 */
    private void hookAccountStub(XC_LoadPackage.LoadPackageParam lp, final String tag) {
        try {
            final Class<?> iface = Class.forName("android.accounts.IAccountManager", false, lp.classLoader);
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    lp.classLoader, new Class<?>[]{iface},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                            Class<?> rt = m.getReturnType();
                            if (rt == void.class) return null;
                            if (rt == boolean.class) return false;
                            if (rt == int.class) return 0;
                            if (rt == long.class) return 0L;
                            if (rt.isArray()) {
                                return java.lang.reflect.Array.newInstance(rt.getComponentType(), 0);
                            }
                            if (java.util.List.class.isAssignableFrom(rt)) {
                                return new java.util.ArrayList<Object>();
                            }
                            return null;
                        }
                    });
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", lp.classLoader,
                    "getSystemService", String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!"account".equals(String.valueOf(param.args[0]))) return;
                                if (param.getResult() != null) return;
                                Class<?> amc = Class.forName("android.accounts.AccountManager",
                                        false, lp.classLoader);
                                for (java.lang.reflect.Constructor<?> ctor : amc.getDeclaredConstructors()) {
                                    Class<?>[] pt = ctor.getParameterTypes();
                                    if (pt.length >= 2 && pt[0] == android.content.Context.class) {
                                        ctor.setAccessible(true);
                                        Object[] args = new Object[pt.length];
                                        args[0] = param.thisObject;
                                        args[1] = proxy;
                                        param.setResult(ctor.newInstance(args));
                                        XposedBridge.log(TAG + ": " + tag + " stub AccountManager created");
                                        return;
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": " + tag + " account stub installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": " + tag + " account stub failed: " + t);
        }
    }
    /** 阻止 XTC 自己的熄屏计时器(goToSleep delay), 交给 LineageOS 超时设置 */
    /** 阻止 XTC 自己的熄屏计时器与超时写入 (安装版类名: com.xtc.i3launcher.bhu/bhg) */
    private void hookXtcSleepTimers(XC_LoadPackage.LoadPackageParam lp) {
        try {
            int n = 0;
            for (String cn : new String[]{"com.xtc.i3launcher.bhu", "com.xtc.hppc.bhu"}) {
                try {
                    Class<?> cl = XposedHelpers.findClass(cn, lp.classLoader);
                    for (final java.lang.reflect.Method m : cl.getDeclaredMethods()) {
                        Class<?>[] pt = m.getParameterTypes();
                        if (pt.length == 2 && pt[0] == android.content.Context.class
                                && pt[1] == long.class) {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    param.setResult(null);
                                    XposedBridge.log(TAG + ": blocked xtc goToSleep timer "
                                            + param.args[1]);
                                }
                            });
                            n++;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            for (String cn : new String[]{"com.xtc.i3launcher.bhg", "com.xtc.hppc.bhg"}) {
                try {
                    Class<?> cl = XposedHelpers.findClass(cn, lp.classLoader);
                    for (final java.lang.reflect.Method m : cl.getDeclaredMethods()) {
                        Class<?>[] pt = m.getParameterTypes();
                        if (pt.length == 2 && pt[0] == android.content.Context.class
                                && pt[1] == int.class
                                && ("b".equals(m.getName()) || "c".equals(m.getName()))) {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    param.setResult(null);
                                    XposedBridge.log(TAG + ": blocked xtc set timeout "
                                            + param.args[1]);
                                }
                            });
                            n++;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            XposedBridge.log(TAG + ": xtc sleep timer hooks x" + n + " (" + lp.packageName + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": xtc sleep timer hook failed: " + t);
        }
    }

    /** 阻止 XTC 修改 screen_off_timeout (以 LineageOS/用户设置为准) */
    private static void hookXtcTimeoutWrites(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> sys = XposedHelpers.findClass(
                    "android.provider.Settings$System", lp.classLoader);
            int n = 0;
            for (final java.lang.reflect.Method m : sys.getDeclaredMethods()) {
                if (!"putInt".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 3) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object name = param.args[1];
                            if ("screen_off_timeout".equals(name)) {
                                param.setResult(Boolean.FALSE);
                                XposedBridge.log(TAG + ": blocked xtc screen_off_timeout write");
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": xtc timeout write hooks x" + n + " (" + lp.packageName + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": xtc timeout hook failed: " + t);
        }
    }
    /** 全局拦截 KeyguardLock.disableKeyguard(), 观察 AOSP 锁屏是否出现 */
    private static void hookDisableKeyguardGlobal(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> kl = XposedHelpers.findClass(
                    "android.app.KeyguardManager$KeyguardLock", lp.classLoader);
            int n = 0;
            for (final java.lang.reflect.Method m : kl.getDeclaredMethods()) {
                if (!"disableKeyguard".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                        XposedBridge.log(TAG + ": disableKeyguard blocked");
                    }
                });
                n++;
            }
            if (n > 0) XposedBridge.log(TAG + ": keyguard disable hook x" + n);
            else XposedBridge.log(TAG + ": keyguard class found but no disableKeyguard method");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": keyguard hook failed: " + t);
        }
    }
    /** 系统无 shortcut 服务: 返回空 ShortcutManager 桩, 避免 getSystemService 为 null 崩溃 */
    private static final java.util.Map<Object, Boolean> sShortcutStubs =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Boolean>());

    private static Object defaultFor(Class<?> rt) {
        if (rt == void.class) return null;
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt.isArray()) return java.lang.reflect.Array.newInstance(rt.getComponentType(), 0);
        if (java.util.List.class.isAssignableFrom(rt)) return new java.util.ArrayList<Object>();
        return null;
    }

    private static void hookShortcutStub(XC_LoadPackage.LoadPackageParam lp) {
        try {
            final Class<?> smc = XposedHelpers.findClass(
                    "android.content.pm.ShortcutManager", lp.classLoader);
            // 1. 为所有 ShortcutManager 方法做空实现兜底(仅对我们的桩实例生效)
            for (final java.lang.reflect.Method m : smc.getDeclaredMethods()) {
                if (m.getName().equals("getSystemService")) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.thisObject != null
                                    && sShortcutStubs.containsKey(param.thisObject)) {
                                param.setResult(defaultFor(m.getReturnType()));
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
            // 2. getSystemService("shortcut") 返回桩实例
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", lp.classLoader,
                    "getSystemService", String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!"shortcut".equals(String.valueOf(param.args[0]))) return;
                                if (param.getResult() != null) return;
                                Object stub = null;
                                // 优先用隐藏构造器(Context, IShortcutService)
                                try {
                                    Class<?> iface = Class.forName(
                                            "android.content.pm.IShortcutService", false,
                                            lp.classLoader);
                                    Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                                            lp.classLoader, new Class<?>[]{iface},
                                            new java.lang.reflect.InvocationHandler() {
                                                @Override
                                                public Object invoke(Object p,
                                                        java.lang.reflect.Method m, Object[] a) {
                                                    return defaultFor(m.getReturnType());
                                                }
                                            });
                                    for (java.lang.reflect.Constructor<?> ctor
                                            : smc.getDeclaredConstructors()) {
                                        Class<?>[] pt = ctor.getParameterTypes();
                                        if (pt.length == 2 && pt[1] == iface) {
                                            ctor.setAccessible(true);
                                            stub = ctor.newInstance(param.thisObject, proxy);
                                            break;
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                                // 兜底: Unsafe 分配实例
                                if (stub == null) {
                                    try {
                                        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                                        java.lang.reflect.Field uf =
                                                unsafeCls.getDeclaredField("theUnsafe");
                                        uf.setAccessible(true);
                                        Object unsafe = uf.get(null);
                                        stub = unsafeCls.getMethod("allocateInstance", Class.class)
                                                .invoke(unsafe, smc);
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (stub != null) {
                                    sShortcutStubs.put(stub, Boolean.TRUE);
                                    param.setResult(stub);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": shortcut stub installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": shortcut stub failed: " + t);
        }
    }
    /** 轮询状态栏根视图/面板, 面板可见时应用控制中心与通知布局 */
    private void startPanelPoller(final Context ctx) {
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (sStatusBarRoot == null) {
                        Object wmg = Class.forName("android.view.WindowManagerGlobal")
                                .getMethod("getInstance").invoke(null);
                        java.util.List<?> roots = (java.util.List<?>) wmg.getClass()
                                .getMethod("getRootViews").invoke(wmg);
                        if (roots != null) {
                            for (Object vr : roots) {
                                try {
                                    View v = (View) vr.getClass().getMethod("getView").invoke(vr);
                                    if (v != null && v.getClass().getName()
                                            .contains("StatusBarWindowView")) {
                                        sStatusBarRoot = (ViewGroup) v;
                                        break;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                    if (sStatusBarRoot != null && sNotificationPanel == null) {
                        int pid2 = sStatusBarRoot.getContext().getResources()
                                .getIdentifier("notification_panel", "id", "com.android.systemui");
                        if (pid2 != 0) sNotificationPanel =
                                sStatusBarRoot.findViewById(pid2);
                    }
                    View p = sNotificationPanel;
                    if (p != null && p.getVisibility() == View.VISIBLE && p.getHeight() > 200) {
                        long now = android.os.SystemClock.uptimeMillis();
                        if (now - sLastCcApply > 600) {
                            sLastCcApply = now;
                        // applyControlCenterTiles(); // 暂缓: 第一版重叠, 待改 TileLayout 方案
                            // applyNotificationTweaks(); // 已撤回: 通知行调整会与原生布局冲突
                            applyPanelOffset();
                            if (sStatusBarRoot != null) startKeyguardServiceIfNeeded(sStatusBarRoot.getContext());
                        }
                    }
                } catch (Throwable ignored) {
                }
                h.postDelayed(this, 800);
            }
        }, 1200);
    }
    /** 控制中心开关: hook TileLayout 的单元格尺寸, 3 列 x 2 行, tile 74x100 */
    private void hookTileLayout(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> tl = XposedHelpers.findClass(
                    "com.android.systemui.qs.TileLayout", lp.classLoader);
            final java.lang.reflect.Field fW = tl.getDeclaredField("mCellWidth");
            final java.lang.reflect.Field fH = tl.getDeclaredField("mCellHeight");
            fW.setAccessible(true);
            fH.setAccessible(true);
            XposedHelpers.findAndHookMethod(tl, "onMeasure", int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof ViewGroup)) return;
                                ViewGroup vg = (ViewGroup) param.thisObject;
                                final int tileW = 74;
                                final int tileH = 100;
                                final int gapX = 24;
                                final int gapY = 0;
                                fW.setInt(vg, tileW + gapX);
                                fH.setInt(vg, tileH + gapY);
                                for (int i = 0; i < vg.getChildCount(); i++) {
                                    View ch = vg.getChildAt(i);
                                    ch.measure(View.MeasureSpec.makeMeasureSpec(
                                                    tileW, View.MeasureSpec.EXACTLY),
                                            View.MeasureSpec.makeMeasureSpec(
                                                    tileH, View.MeasureSpec.EXACTLY));
                                }
                                int rows = 2;
                                int h = rows * tileH + (rows - 1) * gapY + 20;
                                XposedHelpers.callMethod(vg, "setMeasuredDimension",
                                        vg.getMeasuredWidth(), h);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedHelpers.findAndHookMethod(tl, "onLayout",
                    boolean.class, int.class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof ViewGroup)) return;
                                ViewGroup vg = (ViewGroup) param.thisObject;
                                final int tileW = 74;
                                final int tileH = 100;
                                final int gapX = 24;
                                final int gapY = 0;
                                final int left0 = 25;
                                final int top0 = 0;
                                int cols = 3;
                                for (int i = 0; i < vg.getChildCount(); i++) {
                                    View ch = vg.getChildAt(i);
                                    int col = i % cols;
                                    int row = i / cols;
                                    int l = left0 + col * (tileW + gapX);
                                    int tp = top0 + row * (tileH + gapY);
                                    ch.layout(l, tp, l + tileW, tp + tileH);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });            XposedBridge.log(TAG + ": TileLayout.onMeasure hooked (74x100)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook TileLayout failed: " + t);
        }
    }
    private static boolean sKgStarted = false;

    /** 由 SystemUI 自身启动 KeyguardService, 触发其 onCreate */
    static void startKeyguardServiceIfNeeded(Context ctx) {
        if (sKgStarted) return;
        sKgStarted = true;
        try {
            android.content.Intent i = new android.content.Intent();
            i.setClassName("com.android.systemui",
                    "com.android.systemui.keyguard.KeyguardService");
            ctx.startService(i);
            XposedBridge.log(TAG + ": KeyguardService start requested");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": KeyguardService start failed: " + t);
        }
    }
    /** 控制中心整体下移: 亮度条与状态栏行不再重叠 */
    static void applyPanelOffset() {
        final View panel = sNotificationPanel != null ? sNotificationPanel : sStatusBarRoot;
        if (panel == null) return;
        try {
            int bsId = panel.getContext().getResources()
                    .getIdentifier("brightness_slider", "id", "com.android.systemui");
            if (bsId != 0) {
                View bs = panel.findViewById(bsId);
                if (bs != null && bs.getParent() instanceof View) {
                    View row = (View) bs.getParent();
                    ViewGroup.LayoutParams lp = row.getLayoutParams();
                    if (lp instanceof ViewGroup.MarginLayoutParams) {
                        ((ViewGroup.MarginLayoutParams) lp).topMargin = 50;
                        row.setLayoutParams(lp);
                    }
                }
            }
            int qqId = panel.getContext().getResources()
                    .getIdentifier("quick_qs_panel", "id", "com.android.systemui");
            if (qqId != 0) {
                View qq = panel.findViewById(qqId);
                if (qq != null && qq.getVisibility() != View.GONE) {
                    qq.setVisibility(View.GONE);
                }
            }
            View pager = findViewPager(panel);
            if (pager != null) {
                ViewGroup.LayoutParams lp = pager.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).topMargin = 50;
                    pager.setLayoutParams(lp);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static View findViewPager(View v) {
        if (v.getClass().getName().contains("ViewPager")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findViewPager(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }
    /** 实验: 在 SystemUIApplication.startServicesIfNeeded 之前把 KeyguardViewMediator 加进 SERVICES 数组 */
    private static void injectKeyguardComponent(XC_LoadPackage.LoadPackageParam lp, final Context ctx) {
        try {
            final Class<?> appCls = XposedHelpers.findClass(
                    "com.android.systemui.SystemUIApplication", lp.classLoader);
            final Class<?> kvmCls = XposedHelpers.findClass(
                    "com.android.systemui.keyguard.KeyguardViewMediator", lp.classLoader);
            XposedHelpers.findAndHookMethod(appCls, "startServicesIfNeeded", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (ctx.getContentResolver() != null
                                && android.provider.Settings.Global.getInt(
                                        ctx.getContentResolver(), "z8sbf_keyguard_probe", 0) != 1) {
                            return;
                        }
                        java.lang.reflect.Field f = appCls.getDeclaredField("SERVICES");
                        f.setAccessible(true);
                        Class<?>[] old = (Class<?>[]) f.get(param.thisObject);
                        if (old == null) return;
                        for (Class<?> c0 : old) if (c0 == kvmCls) return;
                        Class<?>[] arr = new Class<?>[old.length + 1];
                        System.arraycopy(old, 0, arr, 0, old.length);
                        arr[old.length] = kvmCls;
                        f.set(param.thisObject, arr);
                        // mServices 数组也要同步扩容, 否则 startServicesIfNeeded 越界
                        java.lang.reflect.Field fm = appCls.getDeclaredField("mServices");
                        fm.setAccessible(true);
                        Object ms = fm.get(param.thisObject);
                        int mlen = java.lang.reflect.Array.getLength(ms);
                        Object ms2 = java.lang.reflect.Array.newInstance(
                                ms.getClass().getComponentType(), mlen + 1);
                        System.arraycopy(ms, 0, ms2, 0, mlen);
                        fm.set(param.thisObject, ms2);
                        XposedBridge.log(TAG + ": KeyguardViewMediator injected (SERVICES+1, mServices " + mlen + "->" + (mlen + 1) + ")");
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": inject keyguard component failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + ": startServicesIfNeeded hook installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook startServicesIfNeeded failed: " + t);
        }
    }
    /** 兼容: ROM 无 lineageos ProfileManager, 避免 KeyguardViewMediator.isProfileDisablingKeyguard NPE */
    private void hookKeyguardMediatorFixes(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> kvm = XposedHelpers.findClass(
                    "com.android.systemui.keyguard.KeyguardViewMediator", lp.classLoader);
            int n = 0;
            for (final java.lang.reflect.Method m : kvm.getDeclaredMethods()) {
                String mn = m.getName();
                if ("isProfileDisablingKeyguard".equals(mn)) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });
                    n++;
                } else if ("isInputRestricted".equals(mn)) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(Boolean.FALSE);
                        }
                    });
                    n++;
                }
            }
            XposedBridge.log(TAG + ": keyguard mediator profile fixes x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": keyguard mediator fix failed: " + t);
        }
    }
    /** 我们的锁屏开启时, 隐藏 XTC 自绘锁屏视图 */
    private void hookXtcLockSuppress(XC_LoadPackage.LoadPackageParam lp) {
        try {
            int n = 0;
            for (String nm : new String[]{"com.xtc.keyguard.UnlockGui",
                    "com.xtc.keyguard.UnlockViewImpl"}) {
                final Class<?> cls;
                try {
                    cls = XposedHelpers.findClass(nm, lp.classLoader);
                } catch (Throwable ignored) {
                    continue;
                }
                for (final java.lang.reflect.Constructor<?> ctor : cls.getDeclaredConstructors()) {
                    XposedBridge.hookMethod(ctor, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof View)) return;
                                View v = (View) param.thisObject;
                                boolean on = android.provider.Settings.Global.getInt(
                                        v.getContext().getContentResolver(),
                                        "z8sbf_aosp_lock", 1) == 1;
                                if (on && v.getClass().getName().endsWith("UnlockGui")) {
                                    coverXtcLock(v);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    n++;
                }
            }
            XposedBridge.log(TAG + ": xtc lock suppress hooks x" + n);
            try {
                Class<?> vg = XposedHelpers.findClass("android.view.ViewGroup", lp.classLoader);
                int na = 0;
                for (final java.lang.reflect.Method m : vg.getDeclaredMethods()) {
                    if (!"addView".equals(m.getName()) || m.getParameterTypes().length < 1) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object th = param.thisObject;
                                if (!(th instanceof ViewGroup)) return;
                                if (!"com.xtc.keyguard.UnlockGui".equals(th.getClass().getName())) return;
                                Object a0 = param.args[0];
                                if (!(a0 instanceof View)) return;
                                View child = (View) a0;
                                if (XTC_LOCK_VIEW_TAG.equals(child.getTag())) return;
                                boolean charging = isPluggedInXtc(((View) th).getContext());
                                View ours = ((ViewGroup) th).findViewWithTag(XTC_LOCK_VIEW_TAG);
                                if (ours != null) {
                                    ours.setVisibility(charging ? View.GONE : View.VISIBLE);
                                    if (!charging) ours.bringToFront();
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    na++;
                }
                XposedBridge.log(TAG + ": UnlockGui addView hooks x" + na);
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": UnlockGui addView hook failed: " + t);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": xtc lock suppress failed: " + t);
        }
    }
    private static Object sKgMediator;

    /** 实验: 手动创建并启动 SystemUI KeyguardViewMediator, 再触发显示 */
    private static void startKeyguardMediator(XC_LoadPackage.LoadPackageParam lp, final Context ctx) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?> kvm = XposedHelpers.findClass(
                            "com.android.systemui.keyguard.KeyguardViewMediator",
                            ctx.getClassLoader());
                    Object med = kvm.newInstance();
                    sKgMediator = med;
                    XposedHelpers.callMethod(med, "start");
                    XposedBridge.log(TAG + ": KeyguardViewMediator created+started");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": mediator create failed: " + t);
                    return;
                }
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                            @Override
                            public void run() {
                                Object med = sKgMediator;
                                if (med == null) return;
                                try {
                                    XposedHelpers.callMethod(med, "onSystemReady");
                                    XposedBridge.log(TAG + ": mediator onSystemReady ok");
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + ": mediator onSystemReady failed: " + t);
                                }
                                try {
                                    XposedHelpers.callMethod(med, "handleShow", (Object) null);
                                    XposedBridge.log(TAG + ": mediator handleShow called");
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + ": mediator handleShow failed: " + t);
                                }
                            }
                        }, 2500);
            }
        }, 2500);
    }
    /** 实验: 主动启动/驱动 SystemUI KeyguardService, 看 AOSP 锁屏能否显示 */
    private void hookKeyguardService(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> ks = XposedHelpers.findClass(
                    "com.android.systemui.keyguard.KeyguardService", lp.classLoader);
            XposedHelpers.findAndHookMethod(ks, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object svc = param.thisObject;
                        Object med = null;
                        for (java.lang.reflect.Field f : svc.getClass().getDeclaredFields()) {
                            if (f.getType().getName().contains("KeyguardViewMediator")) {
                                f.setAccessible(true);
                                med = f.get(svc);
                                break;
                            }
                        }
                        if (med == null) {
                            try {
                                java.lang.reflect.Field fm = svc.getClass().getDeclaredField("mKeyguardViewMediator");
                                fm.setAccessible(true);
                                fm.set(svc, sKgMediator);
                                med = sKgMediator;
                            } catch (Throwable ignored) {
                            }
                        }
                        XposedBridge.log(TAG + ": KeyguardService.onCreate med=" + med);
                        if (med == null) return;
                        final Object svc2 = svc;
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        Object binder = null;
                                        try {
                                            java.lang.reflect.Field fb =
                                                    svc2.getClass().getDeclaredField("mBinder");
                                            fb.setAccessible(true);
                                            binder = fb.get(svc2);
                                        } catch (Throwable t) {
                                            XposedBridge.log(TAG + ": binder field failed: " + t);
                                        }
                                        if (binder == null) return;
                                        try {
                                            XposedHelpers.callMethod(binder, "onSystemReady");
                                            XposedBridge.log(TAG + ": binder onSystemReady ok");
                                        } catch (Throwable t) {
                                            XposedBridge.log(TAG + ": binder onSystemReady failed: " + t);
                                        }
                                        try {
                                            Object med3 = null;
                                            for (java.lang.reflect.Field f3 : svc2.getClass().getDeclaredFields()) {
                                                if (f3.getType().getName().contains("KeyguardViewMediator")) {
                                                    f3.setAccessible(true);
                                                    med3 = f3.get(svc2);
                                                    break;
                                                }
                                            }
                                            if (med3 != null) {
                                                XposedHelpers.callMethod(med3, "handleShow", new android.os.Bundle());
                                                XposedBridge.log(TAG + ": mediator handleShow ok");
                                            }
                                        } catch (Throwable t) {
                                            XposedBridge.log(TAG + ": mediator handleShow failed: " + t);
                                        }
                                    }
                                }, 1500);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": keyguard mediator capture failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + ": KeyguardService.onCreated hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": keyguard service hook failed: " + t);
        }
    }
    /* ---------------- AOSP 风格锁屏 (SystemUI 自绘窗口) ---------------- */

    private static final String KEY_AOSP_LOCK = "z8sbf_aosp_lock";
    private static View sLockView;
    private static android.os.Handler sLockHandler;

    /** 锁屏 tick 使用的 Handler(兼容 SystemUI / launcher 两个进程) */
    private static android.os.Handler lockHandler() {
        if (sLockHandler == null) {
            sLockHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        }
        return sLockHandler;
    }

    /** 在 SystemUI 进程内注册锁屏控制 */
    private void installAospLock(final Context ctx) {
        // 方案X: AOSP 锁屏改为注入 XTC 自己的 UnlockGui 窗口, 不再单独建 SystemUI 窗口
        XposedBridge.log(TAG + ": aosp lock: xtc-window overlay mode (SystemUI window disabled)");
    }

    private static boolean aospLockEnabled(Context ctx) {
        try {
            return android.provider.Settings.Global.getInt(
                    ctx.getContentResolver(), KEY_AOSP_LOCK, 1) == 1;
        } catch (Throwable t) {
            return true;
        }
    }

    private static void showAospLock(final Context ctx) {
        if (!aospLockEnabled(ctx)) return;
        if (sLockView != null) return;
        try {
            final android.widget.FrameLayout root = new android.widget.FrameLayout(ctx);
            root.setBackgroundColor(0xFF000000);
            // 自绘壁纸, 避免透出当前应用界面
            final android.widget.ImageView wp = new android.widget.ImageView(ctx);
            wp.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            try {
                android.app.WallpaperManager wmgr =
                        android.app.WallpaperManager.getInstance(ctx);
                android.graphics.drawable.Drawable d = null;
                try {
                    d = wmgr.getDrawable();
                } catch (Throwable ignored) {
                }
                if (d != null) wp.setImageDrawable(d);
                else XposedBridge.log(TAG + ": lock wallpaper null");
            } catch (Throwable ignored) {
            }
            root.addView(wp, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            android.view.View scrim = new android.view.View(ctx);
            scrim.setBackgroundColor(0x99000000);
            root.addView(scrim, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));

            final android.widget.LinearLayout box = new android.widget.LinearLayout(ctx);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, 24, 0, 0);

            final android.widget.ImageView icon = new android.widget.ImageView(ctx);
            try {
                android.content.Context mc = ctx.createPackageContext(
                        "com.kimi.statusbarfix", 0);
                int rid = mc.getResources().getIdentifier(
                        "ic_unlock_circle", "drawable", "com.kimi.statusbarfix");
                if (rid != 0) icon.setImageDrawable(mc.getResources().getDrawable(rid));
            } catch (Throwable ignored) {
            }

            final android.widget.TextView time = new android.widget.TextView(ctx);
            time.setTextColor(0xFFFFFFFF);
            time.setTextSize(38);
            time.setGravity(android.view.Gravity.CENTER);
            android.widget.LinearLayout.LayoutParams tlp =
                    new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = 8;
            box.addView(time, tlp);

            final android.widget.TextView date = new android.widget.TextView(ctx);
            date.setTextColor(0xFFB0B0B0);
            date.setTextSize(12);
            date.setGravity(android.view.Gravity.CENTER);
            box.addView(date);

            final android.widget.TextView battery = new android.widget.TextView(ctx);
            battery.setTextColor(0xFF80D8FF);
            battery.setTextSize(12);
            battery.setGravity(android.view.Gravity.CENTER);
            box.addView(battery);

            final android.widget.TextView hint = new android.widget.TextView(ctx);
            hint.setText("上滑解锁");
            hint.setTextColor(0xFF808080);
            hint.setTextSize(10);
            hint.setGravity(android.view.Gravity.CENTER);
            android.widget.LinearLayout.LayoutParams hlp =
                    new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.topMargin = 16;
            box.addView(hint, hlp);

            android.widget.LinearLayout.LayoutParams ilp =
                    new android.widget.LinearLayout.LayoutParams(62, 62);
            ilp.topMargin = 6;
            box.addView(icon, ilp);

            root.addView(box, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));

            final Runnable tick = new Runnable() {
                @Override
                public void run() {
                    try {
                        java.util.Date now = new java.util.Date();
                        time.setText(new java.text.SimpleDateFormat("HH:mm",
                                java.util.Locale.US).format(now));
                        date.setText(new java.text.SimpleDateFormat("M月d日 EEEE",
                                java.util.Locale.CHINA).format(now));
                        int pct = 0;
                        try {
                            android.os.BatteryManager bm = (android.os.BatteryManager)
                                    ctx.getSystemService(Context.BATTERY_SERVICE);
                            pct = bm.getIntProperty(
                                    android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
                        } catch (Throwable ignored) {
                        }
                        battery.setText(pct + "%");
                    } catch (Throwable ignored) {
                    }
                    if (time.getParent() != null) lockHandler().postDelayed(this, 15000);
                }
            };
            tick.run();

            final Runnable resetAnim = new Runnable() {
                @Override
                public void run() {
                    ironicon_reset(icon);
                }
            };

            root.setOnTouchListener(new View.OnTouchListener() {
                float y0 = -1;

                @Override
                public boolean onTouch(View v, android.view.MotionEvent e) {
                    XposedBridge.log(TAG + ": lockTouch a=" + e.getAction() + " y=" + e.getY());
                    int act = e.getAction();
                    if (act == android.view.MotionEvent.ACTION_DOWN) {
                        y0 = e.getY();
                        icon.animate().cancel();
                    } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                        if (y0 < 0) return true;
                        float d = y0 - e.getY();
                        if (d < 0) d = 0;
                        icon.setTranslationY(-d);
                        float a = 1f - d / 220f;
                        if (a < 0.2f) a = 0.2f;
                        icon.setAlpha(a);
                    } else if (act == android.view.MotionEvent.ACTION_UP
                            || act == android.view.MotionEvent.ACTION_CANCEL) {
                        float d = y0 < 0 ? 0 : (y0 - e.getY());
                        y0 = -1;
                        if (d > 40) {
                            icon.animate().translationY(-260f).alpha(0f)
                                    .setDuration(220)
                                    .withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            hideAospLock(ctx);
                                        }
                                    }).start();
                        } else {
                            resetAnim.run();
                        }
                    }
                    return true;
                }
            });

            android.view.WindowManager wm = (android.view.WindowManager)
                    ctx.getSystemService(Context.WINDOW_SERVICE);
            android.view.WindowManager.LayoutParams lp =
                    new android.view.WindowManager.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            2010,
                            android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN
                                    | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                            android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
            lp.setTitle("z8sbf_lock");
            wm.addView(root, lp);
            sLockView = root;
            XposedBridge.log(TAG + ": aosp lock shown");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": aosp lock show failed: " + t);
        }
    }

    private static android.view.View buildXtcAospLock(final Context ctx, final android.view.View xtcGui) {
        try {
            final android.widget.FrameLayout root = new android.widget.FrameLayout(ctx);
            root.setBackgroundColor(0xFF000000);
            // 自绘壁纸, 避免透出当前应用界面
            final android.widget.ImageView wp = new android.widget.ImageView(ctx);
            wp.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            try {
                android.app.WallpaperManager wmgr =
                        android.app.WallpaperManager.getInstance(ctx);
                android.graphics.drawable.Drawable d = null;
                try {
                    d = wmgr.getDrawable();
                } catch (Throwable ignored) {
                }
                if (d != null) wp.setImageDrawable(d);
                else XposedBridge.log(TAG + ": lock wallpaper null");
            } catch (Throwable ignored) {
            }
            root.addView(wp, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            android.view.View scrim = new android.view.View(ctx);
            scrim.setBackgroundColor(0x99000000);
            root.addView(scrim, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));

            final android.widget.LinearLayout box = new android.widget.LinearLayout(ctx);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            box.setPadding(0, 24, 0, 0);

            final android.widget.ImageView icon = new android.widget.ImageView(ctx);
            try {
                android.content.Context mc = ctx.createPackageContext(
                        "com.kimi.statusbarfix", 0);
                int rid = mc.getResources().getIdentifier(
                        "ic_unlock_circle", "drawable", "com.kimi.statusbarfix");
                if (rid != 0) icon.setImageDrawable(mc.getResources().getDrawable(rid));
            } catch (Throwable ignored) {
            }

            final android.widget.TextView time = new android.widget.TextView(ctx);
            time.setTextColor(0xFFFFFFFF);
            time.setTextSize(38);
            time.setGravity(android.view.Gravity.CENTER);
            android.widget.LinearLayout.LayoutParams tlp =
                    new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = 8;
            box.addView(time, tlp);

            final android.widget.TextView date = new android.widget.TextView(ctx);
            date.setTextColor(0xFFB0B0B0);
            date.setTextSize(12);
            date.setGravity(android.view.Gravity.CENTER);
            box.addView(date);

            final android.widget.TextView battery = new android.widget.TextView(ctx);
            battery.setTextColor(0xFF80D8FF);
            battery.setTextSize(12);
            battery.setGravity(android.view.Gravity.CENTER);
            box.addView(battery);

            final android.widget.TextView hint = new android.widget.TextView(ctx);
            hint.setText("上滑解锁");
            hint.setTextColor(0xFF808080);
            hint.setTextSize(10);
            hint.setGravity(android.view.Gravity.CENTER);
            android.widget.LinearLayout.LayoutParams hlp =
                    new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.topMargin = 16;
            box.addView(hint, hlp);

            android.widget.LinearLayout.LayoutParams ilp =
                    new android.widget.LinearLayout.LayoutParams(62, 62);
            ilp.topMargin = 6;
            box.addView(icon, ilp);

            root.addView(box, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));

            final Runnable tick = new Runnable() {
                @Override
                public void run() {
                    try {
                        java.util.Date now = new java.util.Date();
                        time.setText(new java.text.SimpleDateFormat("HH:mm",
                                java.util.Locale.US).format(now));
                        date.setText(new java.text.SimpleDateFormat("M月d日 EEEE",
                                java.util.Locale.CHINA).format(now));
                        int pct = 0;
                        try {
                            android.os.BatteryManager bm = (android.os.BatteryManager)
                                    ctx.getSystemService(Context.BATTERY_SERVICE);
                            pct = bm.getIntProperty(
                                    android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
                        } catch (Throwable ignored) {
                        }
                        battery.setText(pct + "%");
                    } catch (Throwable ignored) {
                    }
                    if (time.getParent() != null) lockHandler().postDelayed(this, 15000);
                }
            };
            tick.run();

            final Runnable resetAnim = new Runnable() {
                @Override
                public void run() {
                    ironicon_reset(icon);
                }
            };

            root.setOnTouchListener(new View.OnTouchListener() {
                float y0 = -1;

                @Override
                public boolean onTouch(View v, android.view.MotionEvent e) {
                    XposedBridge.log(TAG + ": lockTouch a=" + e.getAction() + " y=" + e.getY());
                    int act = e.getAction();
                    if (act == android.view.MotionEvent.ACTION_DOWN) {
                        y0 = e.getY();
                        icon.animate().cancel();
                    } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                        if (y0 < 0) return true;
                        float d = y0 - e.getY();
                        if (d < 0) d = 0;
                        icon.setTranslationY(-d);
                        float a = 1f - d / 220f;
                        if (a < 0.2f) a = 0.2f;
                        icon.setAlpha(a);
                    } else if (act == android.view.MotionEvent.ACTION_UP
                            || act == android.view.MotionEvent.ACTION_CANCEL) {
                        float d = y0 < 0 ? 0 : (y0 - e.getY());
                        y0 = -1;
                        if (d > 40) {
                            icon.animate().translationY(-260f).alpha(0f)
                                    .setDuration(220)
                                    .withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            unlockViaXtc(xtcGui, icon);
                                        }
                                    }).start();
                        } else {
                            resetAnim.run();
                        }
                    }
                    return true;
                }
            });

            return root;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": build xtc aosp lock failed: " + t);
        }
        return null;
    }

    private static final String XTC_LOCK_VIEW_TAG = "z8sbf_aosp_lock_view";

    /** 方案X: 在 XTC 自己的锁屏窗口(UnlockGui)内注入并覆盖为 AOSP 锁屏 */
    private static volatile View sXtcLockGui;
    private static boolean sLockPowerReceiver;

    /** 是否正在充电(插电) */
    private static boolean isPluggedInXtc(Context ctx) {
        try {
            android.content.Intent i = ctx.registerReceiver(null,
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            if (i != null) {
                return i.getIntExtra("plugged", 0) != 0;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void ensureLockPowerReceiver(Context ctx) {
        if (sLockPowerReceiver) return;
        sLockPowerReceiver = true;
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.content.Intent.ACTION_POWER_CONNECTED);
            f.addAction(android.content.Intent.ACTION_POWER_DISCONNECTED);
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, android.content.Intent i) {
                    View g = sXtcLockGui;
                    XposedBridge.log(TAG + ": lock power state changed, gui=" + (g != null));
                    if (g != null) coverXtcLock(g);
                }
            }, f);
        } catch (Throwable ignored) {
        }
    }

    /** 方案X(改): XTC 原生内容保持不动; 充电时显示 XTC 充电动画, 未充电时用 AOSP 锁屏盖在最上层 */
    static void coverXtcLock(final android.view.View gui) {
        try {
            if (!(gui instanceof android.view.ViewGroup)) return;
            if (gui.getClass().getName().indexOf("UnlockGui") < 0) return;
            android.view.ViewGroup g = (android.view.ViewGroup) gui;
            boolean on = android.provider.Settings.Global.getInt(
                    g.getContext().getContentResolver(), "z8sbf_aosp_lock", 1) == 1;
            if (!on) return;
            sXtcLockGui = g;
            ensureLockPowerReceiver(g.getContext());
            android.view.View mine = g.findViewWithTag(XTC_LOCK_VIEW_TAG);
            if (mine == null) {
                mine = buildXtcAospLock(g.getContext(), gui);
                if (mine == null) return;
                mine.setTag(XTC_LOCK_VIEW_TAG);
                g.addView(mine, new android.widget.RelativeLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT));
                XposedBridge.log(TAG + ": xtc lock covered by aosp view");
            }
            boolean charging = isPluggedInXtc(g.getContext());
            int want = charging ? android.view.View.GONE : android.view.View.VISIBLE;
            if (mine.getVisibility() != want) mine.setVisibility(want);
            if (!charging) mine.bringToFront();
            if (charging) {
                XposedBridge.log(TAG + ": charging -> xtc charge animation shown");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": cover xtc lock failed: " + t);
        }
    }

    /** 通过 XTC 自己的 unlockVisible(false) 让控制器隐藏锁屏窗口 */
    /** 通过 XTC 控制器的 hideWindowUnlockLayout(reason) 完成解锁(充电/未充电通用) */
    private static void unlockViaXtc(android.view.View gui, android.view.View icon) {
        try {
            if (icon != null) ironicon_reset((android.widget.ImageView) icon);
            boolean called = false;
            if (gui != null) {
                Object mediator = null;
                for (java.lang.reflect.Field f : gui.getClass().getDeclaredFields()) {
                    if (f.getType() != null
                            && "com.xtc.i3launcher.cua".equals(f.getType().getName())) {
                        f.setAccessible(true);
                        mediator = f.get(gui);
                        if (mediator != null) break;
                    }
                }
                if (mediator != null) {
                    for (java.lang.reflect.Method m : mediator.getClass().getDeclaredMethods()) {
                        if ("a".equals(m.getName()) && m.getParameterTypes().length == 1
                                && m.getParameterTypes()[0] == String.class) {
                            m.setAccessible(true);
                            m.invoke(mediator, "z8sbf_aosp_lock_unlock");
                            called = true;
                            break;
                        }
                    }
                }
            }
            XposedBridge.log(TAG + ": xtc unlock called=" + called);
            if (!called && gui != null) {
                android.view.WindowManager wm = (android.view.WindowManager)
                        gui.getContext().getSystemService(Context.WINDOW_SERVICE);
                wm.removeView(gui);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": xtc unlock failed: " + t);
        }
    }
    /** 图标回弹动画 */
    private static void ironicon_reset(final android.widget.ImageView icon) {
        icon.animate().translationY(0f).alpha(1f).setDuration(200).start();
    }

    static void hideAospLock(Context ctx) {
        try {
            if (sLockView == null) return;
            android.view.WindowManager wm = (android.view.WindowManager)
                    ctx.getSystemService(Context.WINDOW_SERVICE);
            wm.removeView(sLockView);
            sLockView = null;
            XposedBridge.log(TAG + ": aosp lock dismissed");
        } catch (Throwable t) {
            sLockView = null;
            XposedBridge.log(TAG + ": aosp lock dismiss failed: " + t);
        }
    }
    /* ---------------- 控制中心/通知布局调整 ---------------- */

    private static boolean sQqLayoutHooked = false;
    private static long sLastCcApply = 0;

    /** 控制中心开关: 3 列 x 2 行, 74x100px */
    static void applyControlCenterTiles() {
        XposedBridge.log(TAG + ": cc apply start panel=" + (sNotificationPanel != null));
        final View panel = sNotificationPanel != null ? sNotificationPanel : sStatusBarRoot;
        if (panel == null) return;
        try {
            int pageId = panel.getContext().getResources()
                    .getIdentifier("tile_page", "id", "com.android.systemui");
            if (pageId == 0) return;
            XposedBridge.log(TAG + ": cc no tile_page id");
            final View page = panel.findViewById(pageId);
            if (!(page instanceof ViewGroup)) return;
            final ViewGroup g = (ViewGroup) page;
            if (!sQqLayoutHooked) {
                sQqLayoutHooked = true;
                g.getViewTreeObserver().addOnGlobalLayoutListener(
                        new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                            @Override
                            public void onGlobalLayout() {
                                layoutTiles(g);
            XposedBridge.log(TAG + ": cc tiles applied");
                            }
                        });
            }
            layoutTiles(g);
            XposedBridge.log(TAG + ": cc tiles applied");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": cc tiles failed: " + t);
        }
    }

    private static void layoutTiles(ViewGroup g) {
        try {
            final int tileW = 74;
            final int tileH = 100;
            final int cols = 3;
            final int gapX = 24;
            final int gapY = 20;
            final int startX = 24;
            final int startY = 80;
            final java.util.List<View> tiles = new java.util.ArrayList<>();
            collectTiles(g, tiles);
            for (int idx = 0; idx < tiles.size(); idx++) {
                View ch = tiles.get(idx);
                if (!(ch instanceof ViewGroup)) continue;
                ViewGroup tv = (ViewGroup) ch;
                if (tv.getWidth() != tileW || tv.getHeight() != tileH) {
                    tv.measure(View.MeasureSpec.makeMeasureSpec(tileW, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(tileH, View.MeasureSpec.EXACTLY));
                    tv.layout(tv.getLeft(), tv.getTop(), tv.getLeft() + tileW, tv.getTop() + tileH);
                }
                int col = idx % cols;
                int row = idx / cols;
                int wantX = startX + col * (tileW + gapX);
                int wantY = startY + row * (tileH + gapY);
                int[] loc = new int[2];
                tv.getLocationOnScreen(loc);
                tv.setTranslationX(tv.getTranslationX() + (wantX - loc[0]));
                tv.setTranslationY(tv.getTranslationY() + (wantY - loc[1]));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectTiles(ViewGroup g, java.util.List<View> out) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View ch = g.getChildAt(i);
            if (ch.getClass().getName().contains("QSTileView")) {
                out.add(ch);
            } else if (ch instanceof ViewGroup) {
                collectTiles((ViewGroup) ch, out);
            }
        }
    }

    /** 递归压缩通知动作按钮高度到 36px */
    private static void tuneActionButtons(ViewGroup g, int depth) {
        if (depth > 10) return;
        for (int i = 0; i < g.getChildCount(); i++) {
            View ch = g.getChildAt(i);
            String name = "";
            try {
                name = ch.getResources().getResourceEntryName(ch.getId());
            } catch (Throwable ignored) {
            }
            if (name.startsWith("action") || "actions".equals(name)) {
                ViewGroup.LayoutParams lp = ch.getLayoutParams();
                if (lp != null && lp.height > 36) {
                    lp.height = 36;
                    ch.setLayoutParams(lp);
                }
                if (ch instanceof ViewGroup) {
                    ch.measure(View.MeasureSpec.makeMeasureSpec(
                                    ch.getWidth() > 0 ? ch.getWidth() : 100,
                                    View.MeasureSpec.AT_MOST),
                            View.MeasureSpec.makeMeasureSpec(36, View.MeasureSpec.EXACTLY));
                }
            }
            if (ch instanceof ViewGroup) tuneActionButtons((ViewGroup) ch, depth + 1);
        }
        g.requestLayout();
    }

    /** 通知行: 左右边距 0, 行间距 0, 动作按钮压缩到 36px, 背景保持原生 */
    static void applyNotificationTweaks() {
        final View panel = sNotificationPanel != null ? sNotificationPanel : sStatusBarRoot;
        if (panel == null) return;
        try {
            int scrollerId = panel.getContext().getResources()
                    .getIdentifier("notification_stack_scroller", "id", "com.android.systemui");
            if (scrollerId == 0) return;
            View scroller = panel.findViewById(scrollerId);
            if (scroller instanceof ViewGroup) {
                tuneNotificationChildren((ViewGroup) scroller, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void tuneNotificationChildren(ViewGroup g, int depth) {
        if (depth > 6) return;
        for (int i = 0; i < g.getChildCount(); i++) {
            View ch = g.getChildAt(i);
            String cn = ch.getClass().getName();
            if (cn.contains("ExpandableNotificationRow")) {
                if ("z8sbf_tuned".equals(ch.getTag())) continue;
                ViewGroup.LayoutParams lp = ch.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) lp).leftMargin = 0;
                    ((ViewGroup.MarginLayoutParams) lp).rightMargin = 0;
                    ch.setLayoutParams(lp);
                }
                // 行内动作按钮压到 36px（递归找 action0）
                try {
                    tuneActionButtons((ViewGroup) ch, 0);
                    ch.setTag("z8sbf_tuned");
                } catch (Throwable ignored) {
                }
            }
            if (ch instanceof ViewGroup) tuneNotificationChildren((ViewGroup) ch, depth + 1);
        }
    }
    /** 屏幕高度(px), 取系统 Resources, 兜底 360 */
    private static int screenHeight() {
        try {
            int h = android.content.res.Resources.getSystem().getDisplayMetrics().heightPixels;
            return h > 0 ? h : 360;
        } catch (Throwable t) {
            return 360;
        }
    }

    private static int screenWidth() {
        try {
            int w = android.content.res.Resources.getSystem().getDisplayMetrics().widthPixels;
            return w > 0 ? w : 320;
        } catch (Throwable t) {
            return 320;
        }
    }

    /** 页面是否保留 */
    private static boolean keepPage(Object frag, Context c) {
        try {
            String cn = frag.getClass().getSimpleName();
            if ("OSContactFragment".equals(cn) || "ContactFragment".equals(cn)
                    || "ClockFragment".equals(cn) || "AppFragment".equals(cn)) return true;
            return c == null || Settings.Global.getInt(c.getContentResolver(),
                    KEY_HIDE_OTHER_PAGES, 0) != 1;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 获取当前应用 Context(兜底) */
    private static Context currentAppCtx() {
        try {
            Object app = Class.forName("android.app.AndroidAppHelper")
                    .getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }
    private static java.util.List<Object> filteredPages(java.util.List list, Context c) {
        java.util.List<Object> out = new java.util.ArrayList<Object>();
        if (list == null) return out;
        for (Object o : list) {
            if (keepPage(o, c)) out.add(o);
        }
        return out;
    }
    /** 联系人行删除按钮 */
    private static void addDeleteButton(final Context ctx, final View item,
                                        final Object adapter, final int pos) {
        try {
            if (!(item instanceof android.view.ViewGroup)) return;
            final android.view.ViewGroup vg = (android.view.ViewGroup) item;
            if (vg.getTag(0x5A380003) != null) return;
            Object bean = XposedHelpers.callMethod(adapter, "m2991a", pos);
            if (bean == null) return;
            Object dbc = XposedHelpers.callMethod(bean, "m2368a");
            final String name = (String) XposedHelpers.callMethod(dbc, "getSalutation");
            final String number = (String) XposedHelpers.callMethod(dbc, "getMobileNumber");
            if (number == null || number.length() == 0) return;
            String norm = number.replace(" ", "").replace("-", "");
            if (sInsetLogCount < 60) {
                sInsetLogCount++;
                XposedBridge.log(TAG + ": row num=" + number + " inSet="
                        + sSystemNumbers.contains(norm) + " set=" + sSystemNumbers);
            }
            if (!sSystemNumbers.contains(norm)) return;
            TextView del = new TextView(ctx);
            del.setText("−");
            del.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
            del.setTextColor(0xFFFFFFFF);
            del.setGravity(android.view.Gravity.CENTER);
            del.setBackgroundColor(0xCCE53935);
            int s = (int) (ctx.getResources().getDisplayMetrics().density * 22);
            android.view.ViewGroup.LayoutParams lp = new android.view.ViewGroup.LayoutParams(s, s);
            del.setLayoutParams(lp);
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    new android.app.AlertDialog.Builder(ctx)
                            .setMessage("删除联系人 " + (name != null ? name : number) + " ?")
                            .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface d, int w) {
                                    deleteSystemContact(ctx, number);
                                    try {
                                        java.util.List<Object> sys = buildSystemContacts(ctx);
                                        XposedHelpers.callMethod(adapter, "a", sys, false);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            })
                            .setNegativeButton("取消", null)
                            .show();
                }
            });
            vg.addView(del);
            vg.setTag(0x5A380003, del);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": add delete button failed: " + t);
        }
    }
    private static String findText(android.view.ViewGroup vg, int depth) {
        if (depth > 6) return null;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View ch = vg.getChildAt(i);
            if (ch instanceof TextView) {
                CharSequence cs = ((TextView) ch).getText();
                if (cs != null && cs.length() > 0) return cs.toString();
            }
            if (ch instanceof android.view.ViewGroup) {
                String s = findText((android.view.ViewGroup) ch, depth + 1);
                if (s != null) return s;
            }
        }
        return null;
    }
    /** 列出可安装 APK 的应用, 选择后用 root 设为默认安装器 */
    private static void showInstallerPicker(final Context ctx) {
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            android.content.Intent probe = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW);
            probe.setDataAndType(android.net.Uri.parse("file:///sdcard/z8sbf_probe.apk"),
                    "application/vnd.android.package-archive");
            java.util.List<android.content.pm.ResolveInfo> ris =
                    pm.queryIntentActivities(probe, 0);
            final java.util.LinkedHashSet<String> pkgs = new java.util.LinkedHashSet<String>();
            for (android.content.pm.ResolveInfo ri : ris) {
                pkgs.add(ri.activityInfo.packageName);
            }
            pkgs.add("com.android.packageinstaller");
            final String[] names = pkgs.toArray(new String[0]);
            new android.app.AlertDialog.Builder(ctx)
                    .setTitle("默认安装器")
                    .setItems(names, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int which) {
                            final String chosen = names[which];
                            try {
                                Settings.Global.putString(ctx.getContentResolver(),
                                        "z8sbf_default_installer", chosen);
                            } catch (Throwable ignored) {
                            }
                            XposedBridge.log(TAG + ": default installer -> " + chosen);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": installer picker failed: " + t);
        }
    }
    /** 选择要删除的系统联系人 */
    private static void showDeletePicker(final Context ctx) {
        try {
            android.database.Cursor cur = ctx.getContentResolver().query(
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER},
                    null, null, null);
            if (cur == null) return;
            final java.util.ArrayList<String> names = new java.util.ArrayList<String>();
            final java.util.ArrayList<String> numbers = new java.util.ArrayList<String>();
            try {
                while (cur.moveToNext()) {
                    String nm = cur.getString(0);
                    String num = cur.getString(1);
                    if (num == null) continue;
                    names.add((nm != null ? nm : num) + "\n" + num);
                    numbers.add(num);
                }
            } finally {
                cur.close();
            }
            if (names.isEmpty()) return;
            final boolean[] checked = new boolean[names.size()];
            new android.app.AlertDialog.Builder(ctx)
                    .setTitle("删除联系人")
                    .setMultiChoiceItems(names.toArray(new String[0]), checked,
                            new android.content.DialogInterface.OnMultiChoiceClickListener() {
                                @Override
                                public void onClick(android.content.DialogInterface d, int which, boolean isChecked) {
                                    checked[which] = isChecked;
                                }
                            })
                    .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            for (int i = 0; i < checked.length; i++) {
                                if (checked[i]) deleteSystemContact(ctx, numbers.get(i));
                            }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": delete picker failed: " + t);
        }
    }
    /** 删除系统通讯录联系人(按号码) */
    private static void deleteSystemContact(Context ctx, String number) {
        if (number == null || number.length() == 0) return;
        android.database.Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{android.provider.ContactsContract.CommonDataKinds.Phone.RAW_CONTACT_ID},
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER + "=?",
                    new String[]{number}, null);
            java.util.ArrayList<Long> ids = new java.util.ArrayList<Long>();
            if (cur != null) {
                while (cur.moveToNext()) ids.add(cur.getLong(0));
            }
            for (Long id : ids) {
                ctx.getContentResolver().delete(
                        android.provider.ContactsContract.RawContacts.CONTENT_URI,
                        android.provider.ContactsContract.RawContacts._ID + "=?",
                        new String[]{String.valueOf(id)});
            }
            XposedBridge.log(TAG + ": system contact deleted " + number + " rows=" + ids.size());
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": delete system contact failed: " + t);
        } finally {
            if (cur != null) cur.close();
        }
    }
    /** 写入系统通讯录 */
    private static void insertSystemContact(Context ctx, String name, String number) {
        try {
            java.util.ArrayList<android.content.ContentProviderOperation> ops =
                    new java.util.ArrayList<android.content.ContentProviderOperation>();
            ops.add(android.content.ContentProviderOperation.newInsert(
                    android.provider.ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(android.provider.ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(android.provider.ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build());
            ops.add(android.content.ContentProviderOperation.newInsert(
                    android.provider.ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(android.provider.ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(android.provider.ContactsContract.Data.MIMETYPE,
                            android.provider.ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(android.provider.ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME,
                            name)
                    .build());
            ops.add(android.content.ContentProviderOperation.newInsert(
                    android.provider.ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(android.provider.ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(android.provider.ContactsContract.Data.MIMETYPE,
                            android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                    .withValue(android.provider.ContactsContract.CommonDataKinds.Phone.TYPE,
                            android.provider.ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build());
            ctx.getContentResolver().applyBatch(
                    android.provider.ContactsContract.AUTHORITY, ops);
            XposedBridge.log(TAG + ": system contact inserted " + name + "/" + number);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": insert system contact failed: " + t);
        }
    }
    private static Class<?> findAny(ClassLoader cl, String... names) {
        for (String nm : names) {
            try {
                return XposedHelpers.findClass(nm, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
    private static void ensureContactsObserver(Context c) {
        if (c == null || sContactsObserverOn) return;
        try {
            sContactsObserverOn = true;
            final Context app = c;
            final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable rr = new Runnable() {
                @Override
                public void run() {
                    refreshContacts(app);
                }
            };
            app.getContentResolver().registerContentObserver(
                    android.provider.ContactsContract.Contacts.CONTENT_URI, true,
                    new android.database.ContentObserver(h) {
                        @Override
                        public void onChange(boolean self) {
                            h.removeCallbacks(rr);
                            h.postDelayed(rr, 800);
                        }
                    });
            try {
                IntentFilter rf = new IntentFilter("com.kimi.statusbarfix.REFRESH_CONTACTS");
                app.registerReceiver(new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(Context ctx, Intent it) {
                        refreshContacts(ctx);
                    }
                }, rf);
            } catch (Throwable ignored) {
            }
            XposedBridge.log(TAG + ": contacts observer/receiver installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": contacts observer failed: " + t);
        }
    }
    private static void refreshContacts(Context c) {
        try {
            Object ad = sContactsAdapter;
            if (ad == null) return;
            java.util.List<Object> list = buildSystemContacts(c);
            XposedHelpers.callMethod(ad, "a", list, false);
            XposedBridge.log(TAG + ": contacts refreshed " + list.size());
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": refreshContacts failed: " + t);
        }
    }
    /** 读取系统通讯录, 构造 DbContact 列表 */
    private static java.util.List<Object> buildSystemContacts(Context ctx) {
        java.util.List<Object> out = new java.util.ArrayList<Object>();
        android.database.Cursor cur = null;
        try {
            cur = ctx.getContentResolver().query(
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
                            android.provider.ContactsContract.CommonDataKinds.Phone.CONTACT_ID},
                    null, null,
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            if (cur == null) return out;
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            Class<?> dbc = null;
            for (String nm : new String[]{
                    "com.xtc.i3launcher.contact.bean.DbContact",
                    "com.xtc.hppc.contact.bean.DbContact"}) {
                try {
                    dbc = XposedHelpers.findClass(nm, sLauncherCl);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (dbc == null) throw new ClassNotFoundException("DbContact");
            int idx = 0;
            while (cur.moveToNext()) {
                String name = cur.getString(0);
                String number = cur.getString(1);
                int cid = cur.getInt(2);
                if (number == null || number.length() == 0) continue;
                String key = number.replace(" ", "").replace("-", "");
                if (!seen.add(key)) continue;
                Object o = XposedHelpers.newInstance(dbc);
                String dn = (name != null && name.length() > 0) ? name : number;
                XposedHelpers.callMethod(o, "setRealName", dn);
                XposedHelpers.callMethod(o, "setFriendOriginalName", dn);
                XposedHelpers.callMethod(o, "setSalutation", dn);
                XposedHelpers.callMethod(o, "setRemarkFriendName", 0);
                XposedHelpers.callMethod(o, "setFriendWatchId", "");
                XposedHelpers.callMethod(o, "setContactServerId", "");
                XposedHelpers.callMethod(o, "setPhotoPath", "");
                XposedHelpers.callMethod(o, "setFriendIcon", "");
                XposedHelpers.callMethod(o, "setMobileId", "");
                XposedHelpers.callMethod(o, "setNumberId", "");
                XposedHelpers.callMethod(o, "setCountryCode", "");
                XposedHelpers.callMethod(o, "setCustomIcon", "");
                XposedHelpers.callMethod(o, "setCallAuth", "");
                XposedHelpers.callMethod(o, "setDialogId", "");
                XposedHelpers.callMethod(o, "setGeniusNumber", "");
                XposedHelpers.callMethod(o, "setOpenID", "");
                XposedHelpers.callMethod(o, "setFriendBindNumber", "");
                XposedHelpers.callMethod(o, "setFriendFirmware", "");
                XposedHelpers.callMethod(o, "setFriendModel", "");
                XposedHelpers.callMethod(o, "setAutoCall", 0);
                XposedHelpers.callMethod(o, "setParentReview", 1);
                XposedHelpers.callMethod(o, "setRole", 0);
                XposedHelpers.callMethod(o, "setLastUpdatedTimestamp", 0L);
                XposedHelpers.callMethod(o, "setMissedCallCount", 0);
                XposedHelpers.callMethod(o, "setVideoChatMissedCallCount", 0);
                XposedHelpers.callMethod(o, "setViewSupportContext", 0);
                XposedHelpers.callMethod(o, "setMobileNumber", number);
                XposedHelpers.callMethod(o, "setMobileNumberNew", number);
                XposedHelpers.callMethod(o, "setId", cid);
                XposedHelpers.callMethod(o, "setContactType", 0);
                XposedHelpers.callMethod(o, "setStatus", 0);
                XposedHelpers.callMethod(o, "setIsHide", 0);
                XposedHelpers.callMethod(o, "setIsFrequent", "0");
                XposedHelpers.callMethod(o, "setSupportVideoChat", 0);
                XposedHelpers.callMethod(o, "setSortSn", idx++);
                out.add(o);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": buildSystemContacts failed: " + t);
        } finally {
            if (cur != null) cur.close();
        }
        return out;
    }
    /* ---------------- system_server 侧 ---------------- */

    private static boolean backFixOn(Context c) {
        long now = System.currentTimeMillis();
        if (sBackFixCache < 0 || now - sBackFixAt > 2000) {
            try {
                sBackFixCache = Settings.Global.getInt(c.getContentResolver(), KEY_BACK_FIX, 1);
            } catch (Throwable t) {
                sBackFixCache = 1;
            }
            sBackFixAt = now;
        }
        return sBackFixCache == 1;
    }

    /** 用原生的 transient bar 机制显示/隐藏状态栏 */
    private static void applyBarTransient() {
        Object ctrl = sBarCtrl;
        if (ctrl == null) return;
        boolean want = false;
        try {
            Context c = sSystemCtx;
            if (c != null) {
                want = Settings.Global.getInt(c.getContentResolver(), KEY_BAR_SHOWN, 0) == 1;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (want) {
                XposedHelpers.callMethod(ctrl, "showTransient");
            } else {
                XposedHelpers.callMethod(ctrl, "setBarShowingLw", false);
            }
            XposedBridge.log(TAG + ": transient bar want=" + want);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": transient bar failed: " + t);
        }
    }

    /** 直接改 WMS DisplayContent 的稳定 insets 缓存(隐藏 0 / 显示 48) */
    private static void applyStableInsets() {
        Object wms = sWms;
        if (wms == null) return;
        int top = 0;
        try {
            Context ctx = (Context) XposedHelpers.getObjectField(wms, "mContext");
            if (ctx != null) {
                top = Settings.Global.getInt(ctx.getContentResolver(), KEY_BAR_SHOWN, 0) == 1
                        ? BAR_HEIGHT_PX : 0;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object root = XposedHelpers.getObjectField(wms, "mRoot");
            java.util.List<Object> displays = new java.util.ArrayList<Object>();
            Object[] containers = new Object[]{root, wms};
            for (Object container : containers) {
                if (container == null) continue;
                for (String fn : new String[]{"mChildren", "mDisplayContents", "mDisplays"}) {
                    try {
                        Object v = XposedHelpers.getObjectField(container, fn);
                        if (v instanceof Iterable) {
                            for (Object o : (Iterable<?>) v) if (o != null) displays.add(o);
                        } else if (v instanceof java.util.Map) {
                            displays.addAll(((java.util.Map<?, ?>) v).values());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            boolean changed = false;
            if (!sInsetProbed) {
                sInsetProbed = true;
                try {
                    for (java.lang.reflect.Field fld : wms.getClass().getDeclaredFields()) {
                        String ln = fld.getName().toLowerCase();
                        if (!ln.contains("stable") && !ln.contains("inset")) continue;
                        fld.setAccessible(true);
                        XposedBridge.log(TAG + ": wms field " + fld.getName() + " = " + fld.get(wms));
                    }
                    Object root0 = XposedHelpers.getObjectField(wms, "mRoot");
                    if (root0 != null) {
                        XposedBridge.log(TAG + ": root class " + root0.getClass().getName());
                        for (java.lang.reflect.Field fld : root0.getClass().getDeclaredFields()) {
                            String ln = fld.getName().toLowerCase();
                            if (!ln.contains("stable") && !ln.contains("inset")) continue;
                            fld.setAccessible(true);
                            XposedBridge.log(TAG + ": root field " + fld.getName() + " = " + fld.get(root0));
                        }
                    }
                } catch (Throwable ignored) {
                }
                for (Object dc0 : displays) {
                    try {
                        XposedBridge.log(TAG + ": dc class " + dc0.getClass().getName());
                        for (java.lang.reflect.Field fld : dc0.getClass().getDeclaredFields()) {
                            if (!fld.getName().toLowerCase().contains("inset")
                                    && !fld.getName().toLowerCase().contains("stable")) continue;
                            fld.setAccessible(true);
                            Object v = fld.get(dc0);
                            XposedBridge.log(TAG + ": dc field " + fld.getName() + " = " + v);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            for (Object dc : displays) {
                try {
                    Object r = XposedHelpers.getObjectField(dc, "mStableInsets");
                    if (r instanceof android.graphics.Rect) {
                        android.graphics.Rect rect = (android.graphics.Rect) r;
                        if (rect.top != top) {
                            rect.top = top;
                            changed = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (changed) {
                try {
                    XposedHelpers.callMethod(wms, "requestTraversal");
                } catch (Throwable ignored) {
                }
            }
            XposedBridge.log(TAG + ": stable insets -> " + top + " displays=" + displays.size()
                    + " changed=" + changed);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": applyStableInsets failed: " + t);
        }
    }


    private void hookSystemServer(XC_LoadPackage.LoadPackageParam lp) {
        try { hookSmsDeliveryBridge(lp); } catch (Throwable ignored) { }
        // 拦截 XTC 写/清壁纸(防止重启后被写成黑图)
        try {
            Class<?> wms3 = XposedHelpers.findClass(
                    "com.android.server.wallpaper.WallpaperManagerService", lp.classLoader);
            int nw3 = 0;
            for (final java.lang.reflect.Method m : wms3.getDeclaredMethods()) {
                String mn = m.getName();
                if (!"setWallpaper".equals(mn) && !"clearWallpaper".equals(mn)) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            int uid = android.os.Binder.getCallingUid();
                            Object ipm = Class.forName("android.app.AppGlobals")
                                    .getMethod("getPackageManager").invoke(null);
                            String[] ps = (String[]) XposedHelpers.callMethod(
                                    ipm, "getPackagesForUid", uid);
                            if (ps == null) return;
                            for (String s : ps) {
                                if (s != null && s.startsWith("com.xtc")) {
                                    param.setResult(null);
                                    XposedBridge.log(TAG + ": blocked xtc wallpaper write " + s);
                                    return;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                nw3++;
            }
            XposedBridge.log(TAG + ": xtc wallpaper write block x" + nw3);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": wallpaper write block failed: " + t);
        }
        // 看门狗: 桌面输入 ANR 时直接强制停止(不依赖弹窗流程)
        try {
            Class<?> ae = XposedHelpers.findClass(
                    "com.android.server.am.AppErrors", lp.classLoader);
            int na = 0;
            for (final java.lang.reflect.Method m : ae.getDeclaredMethods()) {
                if (!"handleShowAnrUi".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object msg = param.args[0];
                            Object obj = XposedHelpers.callMethod(msg, "getData");
                            String pn = null;
                            for (String fn : new String[]{"app", "processRecord"}) {
                                try {
                                    Object pr = XposedHelpers.getObjectField(obj, fn);
                                    if (pr != null) {
                                        pn = (String) XposedHelpers.getObjectField(pr, "processName");
                                        if (pn != null) break;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (pn != null && pn.contains("i3launcher")) {
                                XposedBridge.log(TAG + ": watchdog(anr) killing " + pn);
                                Object am = Class.forName("android.app.ActivityManagerNative")
                                        .getMethod("getDefault").invoke(null);
                                XposedHelpers.callMethod(am, "forceStopPackage", pn, 0);
                                param.setResult(null);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                na++;
            }
            XposedBridge.log(TAG + ": watchdog hooks x" + na);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": watchdog hook failed: " + t);
        }

        // 放行 REQUEST_INSTALL_PACKAGES 校验(应用商店/浏览器安装 APK 被拒)
        try {
            Class<?> pms2 = XposedHelpers.findClass(
                    "com.android.server.pm.PackageManagerService", lp.classLoader);
            int nc = 0;
            for (final java.lang.reflect.Method m : pms2.getDeclaredMethods()) {
                String mn = m.getName();
                if (!"checkUidPermission".equals(mn) && !"checkPermission".equals(mn)
                        && !"checkComponentPermission".equals(mn)) continue;
                Class<?>[] pt = m.getParameterTypes();
                boolean permFirst = pt.length > 0 && pt[0] == String.class;
                if (!permFirst) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object p0 = param.args[0];
                            if (p0 != null && "android.permission.REQUEST_INSTALL_PACKAGES"
                                    .equals(String.valueOf(p0))) {
                                param.setResult(0);
                                XposedBridge.log(TAG + ": install perm allowed by pms");
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                nc++;
            }
            XposedBridge.log(TAG + ": pms install-perm hooks x" + nc);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": pms perm hook failed: " + t);
        }
        // 阻止 XTC 动态壁纸(表盘)覆盖用户设置的静态壁纸
        try {
            Class<?> wms = XposedHelpers.findClass(
                    "com.android.server.wallpaper.WallpaperManagerService", lp.classLoader);
            int nw = 0;
            for (final java.lang.reflect.Method m : wms.getDeclaredMethods()) {
                if (!"setWallpaperComponent".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 1) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object cn = param.args[0];
                            if (cn == null) return;
                            String pkg = (String) XposedHelpers.callMethod(cn, "getPackageName");
                            String cls = "";
                            try {
                                cls = (String) XposedHelpers.callMethod(cn, "getClassName");
                            } catch (Throwable ignored) {
                            }
                            String lc = cls == null ? "" : cls.toLowerCase();
                            if ((pkg != null && (pkg.startsWith("com.xtc.clockwidget")
                                    || pkg.startsWith("com.xtc.magiccloud")))
                                    || lc.contains("clockwidget")
                                    || lc.contains("wallpaperservice")) {
                                param.setResult(Boolean.FALSE);
                                XposedBridge.log(TAG + ": blocked xtc wallpaper " + pkg + "/" + cls);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                nw++;
            }
            XposedBridge.log(TAG + ": xtc wallpaper block x" + nw);
            // 拦截 bindWallpaperComponentLocked: 把 XTC 动态壁纸换成原生 ImageWallpaper
            try {
                int nb = 0;
                for (final java.lang.reflect.Method m : wms.getDeclaredMethods()) {
                    if (!"bindWallpaperComponentLocked".equals(m.getName())) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object cn = param.args.length > 0 ? param.args[0] : null;
                                if (cn == null) return;
                                String cs = cn.toString();
                                if (cs.contains("com.xtc")) {
                                    param.args[0] = new android.content.ComponentName(
                                            "com.android.systemui",
                                            "com.android.systemui.ImageWallpaper");
                                    XposedBridge.log(TAG + ": bind wallpaper xtc -> native (" + cs + ")");
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    nb++;
                }
                XposedBridge.log(TAG + ": bindWallpaper hooks x" + nb);
            } catch (Throwable ignored) {
            }
            // 开机/系统就绪后把被 XTC 接管的壁纸组件强制改回原生 ImageWallpaper
            try {
                final java.lang.reflect.Method[] ready = new java.lang.reflect.Method[2];
                for (java.lang.reflect.Method mm : wms.getDeclaredMethods()) {
                    String mn = mm.getName();
                    if ("systemReady".equals(mn) && mm.getParameterTypes().length == 0) ready[0] = mm;
                    if ("systemRunning".equals(mn) && mm.getParameterTypes().length == 0) ready[1] = mm;
                }
                for (final java.lang.reflect.Method mm : ready) {
                    if (mm == null) continue;
                    XposedBridge.hookMethod(mm, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            final Object svc = param.thisObject;
                            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            try {
                                                Object cur = XposedHelpers.getObjectField(svc, "mWallpaperComponent");
                                                String cs = cur == null ? "" : cur.toString();
                                                if (cs.contains("com.xtc")) {
                                                    XposedHelpers.callMethod(svc, "setWallpaperComponent",
                                                            new android.content.ComponentName(
                                                                    "com.android.systemui",
                                                                    "com.android.systemui.ImageWallpaper"));
                                                    XposedBridge.log(TAG + ": wallpaper forced to native (was " + cs + ")");
                                                }
                                            } catch (Throwable t) {
                                                XposedBridge.log(TAG + ": force native wallpaper failed: " + t);
                                            }
                                        }
                                    }, 3000);
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": wallpaper block failed: " + t);
        }
        // 顶部下滑: 和导航栏同一套系统手势监听(旁路, 不占触摸区域)。
        // 回调实现在 PhoneWindowManager 的匿名内部类里(SystemGesturesPointerEventListener.Callbacks),
        // 所以先等监听器构造完, 再对它的 mCallbacks 实例类挂 onSwipeFromTop。
        try {
            Class<?> sg = XposedHelpers.findClass(
                    "com.android.server.policy.SystemGesturesPointerEventListener",
                    lp.classLoader);
            for (java.lang.reflect.Constructor<?> c : sg.getDeclaredConstructors()) {
                XposedBridge.hookMethod(c, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object cb = XposedHelpers.getObjectField(param.thisObject, "mCallbacks");
                            if (cb == null) return;
                            int n = 0;
                            for (Method m : cb.getClass().getDeclaredMethods()) {
                                if ("onSwipeFromBottom".equals(m.getName())) {
                                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                                        @Override
                                        protected void beforeHookedMethod(MethodHookParam q) {
                                            try {
                                                Object pwm = XposedHelpers.getObjectField(q.thisObject, "this$0");
                                                Context ctx = (Context) XposedHelpers.getObjectField(pwm, "mContext");
                                                boolean sup = ctx != null && gestureNavEnabled(ctx) && !navMode3Key(ctx);
                                                XposedBridge.log(TAG + ": swipeFromBottom suppress=" + sup);
                                                if (sup) {
                                                    q.setResult(null); // 手势导航模式下, 不拉起三键导航栏
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    });
                                    continue;
                                }
                                if (!"onSwipeFromTop".equals(m.getName())) continue;
                                XposedBridge.hookMethod(m, new XC_MethodHook() {
                                    @Override
                                    protected void beforeHookedMethod(MethodHookParam q) {
                                        try {
                                            Object pwm0 = XposedHelpers.getObjectField(q.thisObject, "this$0");
                                            Context ctx0 = (Context) XposedHelpers.getObjectField(pwm0, "mContext");
                                            boolean shownNow = false;
                                            if (ctx0 != null) {
                                                try {
                                                    shownNow = Settings.Global.getInt(
                                                            ctx0.getContentResolver(), KEY_BAR_SHOWN, 0) == 1;
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            if (shownNow) {
                                                // 状态栏已显示: 这次下滑交给 ROM 去展开控制中心
                                                return;
                                            }
                                            // 拦掉 ROM 自己的处理, 只显示状态栏
                                            q.setResult(null);
                                            Object pwm = XposedHelpers.getObjectField(q.thisObject, "this$0");
                                            Context ctx = (Context) XposedHelpers.getObjectField(pwm, "mContext");
                                            if (ctx != null) {
                                                ctx.sendBroadcast(new android.content.Intent(ACTION_TOP_SWIPE)
                                                        .addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND));
                                                XposedBridge.log(TAG + ": top swipe");
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                });
                                n++;
                            }
                            XposedBridge.log(TAG + ": onSwipeFromTop hooked x" + n
                                    + " on " + cb.getClass().getName());
                        } catch (Throwable t2) {
                            XposedBridge.log(TAG + ": hook callbacks failed: " + t2);
                        }
                    }
                });
            }
        } catch (Throwable t2) {
            XposedBridge.log(TAG + ": hook SystemGestures failed: " + t2);
        }
        // 稳定 insets: 跟随状态栏实际状态(隐藏 0 / 显示 48), 消除应用顶部 30px 黑边
        // 稳定 insets: 直接改 DisplayContent 缓存(隐藏 0 / 显示 48), 消除应用顶部 30px 黑边
        // 把 policy 的状态栏高度置 0: 应用稳定 insets 不再预留 30px(消除顶部黑边)
        // 探测: 找出是谁在给窗口提供 30px 顶部 inset
        try {
            Class<?> pwmp = XposedHelpers.findClass(
                    "com.android.server.policy.PhoneWindowManager", lp.classLoader);
            for (final Method m : pwmp.getDeclaredMethods()) {
                final String nm = m.getName();
                if (!"getStableInsetsLw".equals(nm) && !"getNonDecorInsetsLw".equals(nm)
                        && !"getSystemDecorRectLw".equals(nm)
                        && !"getStatusBarHeight".equals(nm)) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (sInsetLogCount > 60) return;
                        StringBuilder sb = new StringBuilder(nm);
                        for (Object a : p.args) {
                            if (a instanceof android.graphics.Rect) sb.append(" rect=").append(a);
                        }
                        sb.append(" ret=").append(p.getResult());
                        XposedBridge.log(TAG + ": pwm-probe " + sb);
                        sInsetLogCount++;
                    }
                });
            }
        } catch (Throwable t2) {
            XposedBridge.log(TAG + ": probe failed: " + t2);
        }
        // 探测: 谁能把状态栏重新显示出来
        try {
            Class<?> pwm3 = XposedHelpers.findClass(
                    "com.android.server.policy.PhoneWindowManager", lp.classLoader);
            StringBuilder sb3 = new StringBuilder();
            for (Method m : pwm3.getDeclaredMethods()) {
                String n3 = m.getName().toLowerCase();
                if (n3.contains("statusbar") || n3.contains("barshowing") || n3.contains("showbar")) {
                    sb3.append(m.getName()).append(" ");
                }
            }
            XposedBridge.log(TAG + ": pwm statusbar methods [" + sb3 + "]");
            Class<?> wms3 = XposedHelpers.findClass(
                    "com.android.server.wm.WindowManagerService", lp.classLoader);
            StringBuilder sb4 = new StringBuilder();
            for (Method m : wms3.getDeclaredMethods()) {
                String n4 = m.getName().toLowerCase();
                if (n4.contains("statusbar") || n4.contains("barshowing") || n4.contains("showbar")) {
                    sb4.append(m.getName()).append(" ");
                }
            }
            XposedBridge.log(TAG + ": wms statusbar methods [" + sb4 + "]");
        } catch (Throwable t3) {
            XposedBridge.log(TAG + ": statusbar probe failed: " + t3);
        }
        try {
            Class<?> wsc = XposedHelpers.findClass("com.android.server.wm.WindowState", lp.classLoader);
            StringBuilder sbw = new StringBuilder();
            for (Method m : wsc.getDeclaredMethods()) {
                String n = m.getName().toLowerCase();
                if (n.contains("visibility") || n.contains("policyvisible")) sbw.append(m.getName()).append(" ");
            }
            XposedBridge.log(TAG + ": windowstate visibility methods [" + sbw + "]");
        } catch (Throwable t9) {
            XposedBridge.log(TAG + ": ws probe failed: " + t9);
        }

        try {
            Class<?> wmsP = XposedHelpers.findClass(
                    "com.android.server.wm.WindowManagerService", lp.classLoader);
            StringBuilder sbA = new StringBuilder();
            for (java.lang.reflect.Field fld : wmsP.getDeclaredFields()) {
                String ln = fld.getName().toLowerCase();
                if (ln.contains("statusbar") || ln.contains("bar")) sbA.append(fld.getName()).append(" ");
            }
            XposedBridge.log(TAG + ": wms bar fields [" + sbA + "]");
            Class<?> pwmP = XposedHelpers.findClass(
                    "com.android.server.policy.PhoneWindowManager", lp.classLoader);
            StringBuilder sbB = new StringBuilder();
            for (java.lang.reflect.Field fld : pwmP.getDeclaredFields()) {
                String ln = fld.getName().toLowerCase();
                if (ln.contains("statusbar") || ln.contains("bar")) sbB.append(fld.getName()).append(" ");
            }
            XposedBridge.log(TAG + ": pwm bar fields [" + sbB + "]");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": bar field probe failed: " + t);
        }
        // 探测 BarController(mStatusBarController) 的方法和状态字段
        try {
            Class<?> pwmB = XposedHelpers.findClass(
                    "com.android.server.policy.PhoneWindowManager", lp.classLoader);
            for (java.lang.reflect.Constructor<?> c : pwmB.getDeclaredConstructors()) {
                XposedBridge.hookMethod(c, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object ctrl = XposedHelpers.getObjectField(param.thisObject, "mStatusBarController");
                            if (ctrl == null) {
                                XposedBridge.log(TAG + ": statusBarController null");
                                return;
                            }
                            sBarCtrl = ctrl;
                            try {
                                Context ctxB = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                                if (ctxB != null) {
                                    sSystemCtx = ctxB;
                                    final android.os.Handler hB = new android.os.Handler(Looper.getMainLooper());
                                    ctxB.getContentResolver().registerContentObserver(
                                            Settings.Global.getUriFor(KEY_BAR_SHOWN), false,
                                            new ContentObserver(hB) {
                                                @Override
                                                public void onChange(boolean self) {
                                                    applyBarTransient();
                                                }
                                            });
                                    XposedBridge.log(TAG + ": bar_shown observer installed");
                                }
                            } catch (Throwable t9) {
                                XposedBridge.log(TAG + ": bar_shown observer failed: " + t9);
                            }
                            StringBuilder sb = new StringBuilder();
                            for (Method m : ctrl.getClass().getDeclaredMethods()) {
                                sb.append(m.getName()).append(" ");
                            }
                            XposedBridge.log(TAG + ": barcontroller class " + ctrl.getClass().getName()
                                    + " super " + ctrl.getClass().getSuperclass());
                            XposedBridge.log(TAG + ": barcontroller methods [" + sb + "]");
                            Class<?> sup = ctrl.getClass().getSuperclass();
                            if (sup != null && sup != Object.class) {
                                StringBuilder sb2 = new StringBuilder();
                                for (Method m2 : sup.getDeclaredMethods()) sb2.append(m2.getName()).append(" ");
                                XposedBridge.log(TAG + ": barcontroller super methods [" + sb2 + "]");
                                StringBuilder fb2 = new StringBuilder();
                                for (java.lang.reflect.Field fld : sup.getDeclaredFields()) {
                                    if (fld.getType() == boolean.class || fld.getType() == int.class) {
                                        fld.setAccessible(true);
                                        fb2.append(fld.getName()).append("=").append(fld.get(ctrl)).append(" ");
                                    }
                                }
                                XposedBridge.log(TAG + ": barcontroller super state [" + fb2 + "]");
                            }
                            StringBuilder fb = new StringBuilder();
                            for (java.lang.reflect.Field fld : ctrl.getClass().getDeclaredFields()) {
                                String ln = fld.getName();
                                if (fld.getType() == boolean.class || fld.getType() == int.class) {
                                    fld.setAccessible(true);
                                    fb.append(ln).append("=").append(fld.get(ctrl)).append(" ");
                                }
                            }
                            XposedBridge.log(TAG + ": barcontroller state [" + fb + "]");
                        } catch (Throwable t3) {
                            XposedBridge.log(TAG + ": barcontroller probe failed: " + t3);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": barcontroller probe hook failed: " + t);
        }
        // M2: 在 PhoneWindowManager.init 之后拿到 mStatusBarController(原生 BarController)
        try {
            Class<?> pwmI = XposedHelpers.findClass(
                    "com.android.server.policy.PhoneWindowManager", lp.classLoader);
            int ni = 0;
            for (Method m : pwmI.getDeclaredMethods()) {
                if (!"init".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object ctrl = XposedHelpers.getObjectField(param.thisObject, "mStatusBarController");
                            if (ctrl == null) {
                                XposedBridge.log(TAG + ": statusBarController null");
                                return;
                            }
                            sBarCtrl = ctrl;
                            Context ctxI = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                            sSystemCtx = ctxI;
                            if (ctxI != null) {
                                ctxI.getContentResolver().registerContentObserver(
                                        Settings.Global.getUriFor(KEY_BAR_SHOWN), false,
                                        new ContentObserver(new Handler(Looper.getMainLooper())) {
                                            @Override
                                            public void onChange(boolean self) {
                                                applyBarTransient();
                                            }
                                        });
                                XposedBridge.log(TAG + ": bar_shown observer installed (init)");
                            }
                        } catch (Throwable t4) {
                            XposedBridge.log(TAG + ": pwm init hook failed: " + t4);
                        }
                    }
                });
                ni++;
            }
            XposedBridge.log(TAG + ": pwm init hooked x" + ni);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook pwm init failed: " + t);
        }
        // 返回键修复: 让注入的 BACK 键能到达应用(action PASS_TO_USER)
        try {
            Class<?> pwmK = XposedHelpers.findClass(
                    "com.android.server.policy.PhoneWindowManager", lp.classLoader);
            int nk = 0;
            for (Method m : pwmK.getDeclaredMethods()) {
                if (!"interceptKeyBeforeQueueing".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 2) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object ev = param.args[0];
                            if (!(ev instanceof android.view.KeyEvent)) return;
                            if (((android.view.KeyEvent) ev).getKeyCode()
                                    != android.view.KeyEvent.KEYCODE_BACK) return;
                            Context c = sSystemCtx;
                            if (c == null || !backFixOn(c)) return;
                            Object r = param.getResult();
                            if (r instanceof Integer) {
                                param.setResult(((Integer) r) | 1); // ACTION_PASS_TO_USER
                                XposedBridge.log(TAG + ": back pass-through " + r);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                nk++;
            }
            XposedBridge.log(TAG + ": interceptKeyBeforeQueueing hooked x" + nk);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook interceptKey failed: " + t);
        }
        // 直接屏蔽 AppNotRespondingDialog(桌面进程)
        try {
            final Class<?> dlg = XposedHelpers.findClass(
                    "com.android.server.am.AppNotRespondingDialog", lp.classLoader);
            for (final java.lang.reflect.Constructor<?> ctor : dlg.getDeclaredConstructors()) {
                XposedBridge.hookMethod(ctor, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            String pn = null;
                            for (Object a : param.args) {
                                if (a == null) continue;
                                for (String fn : new String[]{"processName"}) {
                                    try {
                                        pn = (String) XposedHelpers.getObjectField(a, fn);
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (pn == null) {
                                    for (String fn : new String[]{"app", "proc", "processRecord"}) {
                                        try {
                                            Object pr = XposedHelpers.getObjectField(a, fn);
                                            if (pr != null) {
                                                pn = (String) XposedHelpers.getObjectField(pr, "processName");
                                                if (pn != null) break;
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                                if (pn != null) break;
                            }
                            if (pn != null) {
                                sAnrPn = pn;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
            XposedHelpers.findAndHookMethod(android.app.Dialog.class, "show", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!param.thisObject.getClass().getName().contains("AppNotRespondingDialog")) return;
                        Object pn = sAnrPn;
                        XposedBridge.log(TAG + ": ANR dialog show pn=" + pn);
                        if (pn != null && String.valueOf(pn).contains("i3launcher")) {
                            param.setResult(null);
                            XposedBridge.log(TAG + ": ANR watchdog killing launcher");
                            try {
                                Object am = Class.forName("android.app.ActivityManagerNative")
                                        .getMethod("getDefault").invoke(null);
                                XposedHelpers.callMethod(am, "forceStopPackage",
                                        String.valueOf(pn), 0);
                                XposedBridge.log(TAG + ": launcher force-stopped");
                            } catch (Throwable t2) {
                                XposedBridge.log(TAG + ": watchdog force-stop failed: " + t2);
                            }
                        } else if (pn != null && String.valueOf(pn).contains("deepseek")) {
                            param.setResult(null);
                            XposedBridge.log(TAG + ": ANR dialog suppressed pn=" + pn);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + ": AppNotRespondingDialog hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": anr dialog class hook failed: " + t);
        }
        // 屏蔽桌面 :push 进程的 ANR 弹窗(startForegroundService 未及时 startForeground)
        try {
            Class<?> ae = XposedHelpers.findClass("com.android.server.am.AppErrors", lp.classLoader);
            int n = 0;
            for (final Method m : ae.getDeclaredMethods()) {
                if (!m.getName().toLowerCase().contains("anr")) continue;
                if (m.getParameterTypes().length != 1) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object a = param.args[0];
                            Object data = a;
                            if (a instanceof android.os.Message) {
                                data = ((android.os.Message) a).obj;
                            }
                            String pn = null;
                            if (data != null) {
                                try {
                                    pn = (String) XposedHelpers.getObjectField(data, "processName");
                                } catch (Throwable ignored) {
                                }
                                if (pn == null) {
                                    for (String fn : new String[]{"app", "proc", "processRecord"}) {
                                        try {
                                            Object pr = XposedHelpers.getObjectField(data, fn);
                                            if (pr != null) {
                                                pn = (String) XposedHelpers.getObjectField(pr, "processName");
                                                if (pn != null) break;
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                            }
                            XposedBridge.log(TAG + ": anr dialog " + m.getName() + " pn=" + pn);
                            if (pn != null && pn.contains("i3launcher:push")) {
                                param.setResult(null);
                                XposedBridge.log(TAG + ": suppress ANR dialog " + pn);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": anr dialog hooks=" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": anr hook failed: " + t);
        }
        // 默认安装器: Xposed 层把 APK 安装意图重定向到选定应用
        try {
            Class<?> pms = XposedHelpers.findClass(
                    "com.android.server.pm.PackageManagerService", lp.classLoader);
            int n = 0;
            for (final Method m : pms.getDeclaredMethods()) {
                if (!"resolveIntent".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length < 4 || p[0] != android.content.Intent.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            android.content.Intent it = (android.content.Intent) param.args[0];
                            if (it == null) return;
                            boolean inst = android.content.Intent.ACTION_INSTALL_PACKAGE
                                    .equals(it.getAction());
                            if (!inst && android.content.Intent.ACTION_VIEW.equals(it.getAction())) {
                                String type = it.getType();
                                inst = type != null && type.contains("package-archive");
                            }
                            if (!inst) return;
                            Context sc = sSystemCtx;
                            if (sc == null) return;
                            final String chosen = Settings.Global.getString(
                                    sc.getContentResolver(), "z8sbf_default_installer");
                            if (chosen == null || chosen.length() == 0) return;
                            android.content.Intent probe = new android.content.Intent(it);
                            probe.setComponent(null);
                            probe.setPackage(chosen);
                            Object res = XposedHelpers.callMethod(param.thisObject,
                                    "queryIntentActivities", probe, it.getType(), 0, 0);
                            java.util.List list = (java.util.List) res;
                            if (list == null || list.isEmpty()) return;
                            Object ri = list.get(0);
                            android.content.pm.ActivityInfo ai =
                                    (android.content.pm.ActivityInfo) XposedHelpers.getObjectField(ri, "activityInfo");
                            if (ai == null) return;
                            it.setComponent(new android.content.ComponentName(
                                    ai.packageName, ai.name));
                            XposedBridge.log(TAG + ": install intent -> " + ai.packageName);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": installer redirect hooks=" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": installer redirect hook failed: " + t);
        }
        // v3.0: 移除了 PhoneWindowManager.adjustSystemUiVisibilityLw 的"剥掉
        // FULLSCREEN/IMMERSIVE"hook —— 它会把所有应用强制变成非全屏。
        // 现在全屏应用可以正常隐藏状态栏, 状态栏的常驻由下面的 hideLw 拦截保证。

        // 拦截 WMS 对状态栏窗口执行的 hideLw。
        // 注意: 该 ROM 的 hideLw 返回 boolean, 早期版本 setResult(null) 会让 YAHFA
        // 拆箱 null 抛 NPE, 打断 performSurfacePlacement, 造成整机卡顿。
        try {
            Class<?> ws = XposedHelpers.findClass("com.android.server.wm.WindowState", lp.classLoader);
            int n = 0;
            for (final Method m : ws.getDeclaredMethods()) {
                if (!"hideLw".equals(m.getName())) continue;
                final Class<?> rt = m.getReturnType();
                if (rt != void.class && rt != boolean.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object attrs = XposedHelpers.callMethod(param.thisObject, "getAttrs");
                            int type = XposedHelpers.getIntField(attrs, "type");
                            // TYPE_STATUS_BAR=2000, TYPE_NAVIGATION_BAR=2019
                            if (type == 2000 || type == 2019) {
                                param.setResult(rt == boolean.class ? Boolean.FALSE : null);
                                int hits = ++sHideLwHits;
                                if (hits % 200 == 0) {
                                    XposedBridge.log(TAG + ": hideLw intercepted x" + hits);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
                XposedBridge.log(TAG + ": WindowState.hideLw hooked ret=" + rt.getSimpleName());
            }
            XposedBridge.log(TAG + ": WindowState.hideLw hooked x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook WindowState.hideLw failed: " + t);
        }
    }

    /* ---------------- 启动器侧: 屏蔽 XTC 下拉 ---------------- */

    /** DeepSeek: 禁用数美风控 SDK(其 native 库 libsmsdk.so 在此 ROM 上崩溃) */
    private void hookDeepSeek(XC_LoadPackage.LoadPackageParam lp) {
        // 绕过 systemplus 对 Editor.prepareCursorControllers 的反射替换(会因 API33 类缺失崩溃)
        try {
            Class<?> ed = XposedHelpers.findClass("android.widget.Editor", lp.classLoader);
            int ne = 0;
            for (Method m : ed.getDeclaredMethods()) {
                if (!"prepareCursorControllers".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
                ne++;
            }
            XposedBridge.log(TAG + ": deepseek editor bypass x" + ne);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": deepseek editor bypass failed: " + t);
        }
        try {
            java.lang.reflect.Method[] ms = new java.lang.reflect.Method[0];
            Class<?> sdk = null;
            for (String nm : new String[]{
                    "com.ishumei.smantifraud.dfp.SMSDK",
                    "com.ishumei.smantifraud.IServiceImp",
                    "com.ishumei.smantifraud.AbsDetector",
                    "com.ishumei.smantifraud.SmAntiFraud"}) {
                try {
                    sdk = XposedHelpers.findClass(nm, lp.classLoader);
                } catch (Throwable ignored) {
                    continue;
                }
                for (final java.lang.reflect.Method m : sdk.getDeclaredMethods()) {
                    if (m.getReturnType() == void.class) {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.setResult(null);
                            }
                        });
                    } else if (m.getReturnType() == boolean.class) {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.setResult(Boolean.FALSE);
                            }
                        });
                    } else if (m.getReturnType() == int.class) {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.setResult(0);
                            }
                        });
                    }
                }
                XposedBridge.log(TAG + ": deepseek sdk hooked " + nm);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": deepseek sdk hook failed: " + t);
        }
    }
    /** 安装器诊断: 记录启动意图与 finish 时机 */
    private void hookPackageInstaller(XC_LoadPackage.LoadPackageParam lp) {
        // 修复: 第三方应用 startActivity 启动时 getCallingPackage() 为空 -> 权限校验失败
        try {
            XposedBridge.log(TAG + ": installer hooks start");
            // 诊断2: 记录 installer 实际走的权限校验
            try {
                Class<?> impl = XposedHelpers.findClass(
                        "android.app.ContextImpl", lp.classLoader);
                for (final Method m : impl.getDeclaredMethods()) {
                    if (!"checkPermission".equals(m.getName())) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                XposedBridge.log(TAG + ": ctx.checkPermission "
                                        + java.util.Arrays.toString(param.args) + " = " + param.getResult());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
                Class<?> proxy = XposedHelpers.findClass(
                        "android.content.pm.IPackageManager$Stub$Proxy", lp.classLoader);
                for (final Method m : proxy.getDeclaredMethods()) {
                    if (!"checkPermission".equals(m.getName())) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                XposedBridge.log(TAG + ": pmProxy.checkPermission "
                                        + java.util.Arrays.toString(param.args) + " = " + param.getResult());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
                XposedBridge.log(TAG + ": installer perm diag2 installed");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": perm diag2 failed: " + t);
            }
            // 诊断: 记录安装器的权限校验
            try {
                Class<?> apm = XposedHelpers.findClass(
                        "android.app.ApplicationPackageManager", lp.classLoader);
                for (final Method m : apm.getDeclaredMethods()) {
                    if (!"checkPermission".equals(m.getName())) continue;
                    if (m.getParameterTypes().length != 2) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                XposedBridge.log(TAG + ": checkPermission(" + param.args[0]
                                        + "," + param.args[1] + ") = " + param.getResult());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
            XposedHelpers.findAndHookMethod(android.app.Activity.class, "getCallingPackage",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.getResult() != null) return;
                                if (!param.thisObject.getClass().getName()
                                        .startsWith("com.android.packageinstaller")) return;
                                Object pkg = null;
                                try {
                                    pkg = XposedHelpers.callMethod(param.thisObject,
                                            "getLaunchedFromPackage");
                                } catch (Throwable ignored) {
                                }
                                if (pkg == null) {
                                    try {
                                        Object uid = XposedHelpers.callMethod(param.thisObject,
                                                "getLaunchedFromUid");
                                        Object app = Class.forName("android.app.AndroidAppHelper")
                                                .getMethod("currentApplication").invoke(null);
                                        if (app != null && uid != null) {
                                            pkg = ((Context) app).getPackageManager()
                                                    .getNameForUid((Integer) uid);
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (pkg != null) {
                                    param.setResult(pkg);
                                    XposedBridge.log(TAG + ": installer callingPackage -> " + pkg);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": installer callingPackage hook failed: " + t);
        }
        try {
            Class<?> is = XposedHelpers.findClass(
                    "com.android.packageinstaller.InstallStart", lp.classLoader);
            XposedHelpers.findAndHookMethod(is, "onCreate", android.os.Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                android.content.Intent it = ((android.app.Activity) param.thisObject).getIntent();
                                XposedBridge.log(TAG + ": installer intent act=" + it.getAction()
                                        + " data=" + it.getData() + " type=" + it.getType()
                                        + " flags=0x" + Integer.toHexString(it.getFlags())
                                        + " extras=" + it.getExtras());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": installer diagnostics installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": installer diagnostics failed: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(android.app.Activity.class, "finish",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (param.thisObject.getClass().getName()
                                        .startsWith("com.android.packageinstaller")) {
                                    StringBuilder sb = new StringBuilder();
                                    StackTraceElement[] st = new Throwable().getStackTrace();
                                    for (int si = 0; si < st.length && si < 8; si++) {
                                        sb.append(" | ").append(st[si].getClassName()).append(".").append(st[si].getMethodName());
                                    }
                                    XposedBridge.log(TAG + ": installer finish "
                                            + param.thisObject.getClass().getSimpleName() + sb);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable ignored) {
        }
        // REQUEST_INSTALL_PACKAGES 校验放行(否则第三方应用启动安装会被拒)
        try {
            Class<?> apm = XposedHelpers.findClass(
                    "android.app.ApplicationPackageManager", lp.classLoader);
            int nh = 0;
            for (Method m : apm.getDeclaredMethods()) {
                if (!"checkPermission".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 2) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object p0 = param.args[0];
                            if (p0 != null && "android.permission.REQUEST_INSTALL_PACKAGES"
                                    .equals(String.valueOf(p0))) {
                                param.setResult(0);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                nh++;
            }
            XposedBridge.log(TAG + ": installer perm bypass x" + nh);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": installer perm bypass failed: " + t);
        }
        // content:// 安装意图: 复制到本地文件后以 file:// 重新分发
        try {
            Class<?> is4 = XposedHelpers.findClass(
                    "com.android.packageinstaller.InstallStart", lp.classLoader);
            XposedHelpers.findAndHookMethod(is4, "onCreate", android.os.Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                android.app.Activity act = (android.app.Activity) param.thisObject;
                                android.content.Intent it = act.getIntent();
                                android.net.Uri d = it.getData();
                                if (d == null || !"content".equals(d.getScheme())) return;
                                String type = it.getType();
                                if (type == null || !type.contains("package-archive")) return;
                                java.io.File out = new java.io.File(act.getCacheDir(), "z8sbf_install.apk");
                                java.io.InputStream in = act.getContentResolver().openInputStream(d);
                                java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
                                byte[] buf = new byte[8192];
                                int n;
                                while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                                fo.close();
                                in.close();
                                it.setDataAndType(android.net.Uri.fromFile(out), type);
                                it.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                XposedBridge.log(TAG + ": installer content->file " + out);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": installer content->file failed: " + t);
                            }
                        }
                    });
            XposedBridge.log(TAG + ": installer content fix installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": installer content fix failed: " + t);
        }

    }
    /** 时钟: 屏蔽 ShortcutManager 为空导致的崩溃(该 ROM 无 shortcut 服务) */
    private void hookDeskClock(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> c = XposedHelpers.findClass("auc", lp.classLoader);
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (!"a".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 0) continue;
                if (m.getReturnType() != Void.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": deskclock shortcut update skipped x" + n);
            try {
                Class<?> aue = XposedHelpers.findClass("aue", lp.classLoader);
                int n2 = 0;
                for (Method m2 : aue.getDeclaredMethods()) {
                    if (!"a".equals(m2.getName())) continue;
                    if (m2.getParameterTypes().length != 0) continue;
                    if (m2.getReturnType() != Void.class) continue;
                    XposedBridge.hookMethod(m2, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(null);
                        }
                    });
                    n2++;
                }
                XposedBridge.log(TAG + ": deskclock updateShortcuts skipped x" + n2);
            } catch (Throwable t2) {
                XposedBridge.log(TAG + ": deskclock aue hook failed: " + t2);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": deskclock hook failed: " + t);
        }
    }
    private static byte[] readSmall(java.io.File f) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] b = new byte[512];
            int n = in.read(b);
            in.close();
            if (n <= 0) return null;
            byte[] o = new byte[n];
            System.arraycopy(b, 0, o, 0, n);
            return o;
        } catch (Throwable t) {
            return null;
        }
    }
    /** 拦截 PushService/InnerService 启动 */
    private static void blockPushStart(XC_MethodHook.MethodHookParam param) {
        try {
            if (sSystemCtx != null && Settings.Global.getInt(
                    sSystemCtx.getContentResolver(), KEY_DISABLE_PUSH, 1) != 1) {
                return;
            }
            Object a0 = param.args[0];
            if (!(a0 instanceof android.content.Intent)) return;
            android.content.Intent it = (android.content.Intent) a0;
            android.content.ComponentName cn = it.getComponent();
            if (cn == null) return;
            String cls = cn.getClassName();
            if (cls == null) return;
            if (cls.contains("PushService") || cls.contains("InnerService")) {
                param.setResult(null);
                XposedBridge.log(TAG + ": push service blocked " + cls);
            }
        } catch (Throwable ignored) {
        }
    }
    private void hookLauncher(XC_LoadPackage.LoadPackageParam lp) {
        hookXtcSleepTimers(lp);
        hookXtcLockSuppress(lp);
        // 开机后守护: 桌面进程若被 SIGSTOP(状态 t) 或卡死, 直接杀掉重启
        try {
            final android.os.Handler wh =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            wh.postDelayed(new Runnable() {
                int tries = 0;
                @Override
                public void run() {
                    try {
                        tries++;
                        if (sSystemCtx != null && Settings.Global.getInt(
                                sSystemCtx.getContentResolver(), KEY_BOOT_WATCHDOG, 1) != 1) {
                            return;
                        }
                        java.io.File[] ps = new java.io.File("/proc").listFiles();
                        if (ps != null) {
                            for (java.io.File d : ps) {
                                String nm = d.getName();
                                if (nm.length() == 0 || !Character.isDigit(nm.charAt(0))) continue;
                                try {
                                    byte[] cb = readSmall(new java.io.File(d, "cmdline"));
                                    if (cb == null) continue;
                                    String cmd = new String(cb).trim();
                                    if (!"com.xtc.i3launcher".equals(cmd)) continue;
                                    byte[] sb = readSmall(new java.io.File(d, "stat"));
                                    if (sb == null) continue;
                                    String st = new String(sb);
                                    int p1 = st.indexOf(')');
                                    if (p1 < 0 || p1 + 2 >= st.length()) continue;
                                    char state = st.charAt(p1 + 2);
                                    if (state == 't' || state == 'T') {
                                        int pid = Integer.parseInt(nm);
                                        XposedBridge.log(TAG + ": boot watchdog kill stuck launcher pid=" + pid);
                                        android.os.Process.killProcess(pid);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (tries < 30) wh.postDelayed(this, 10000);
                }
            }, 20000);
            XposedBridge.log(TAG + ": boot watchdog armed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": boot watchdog failed: " + t);
        }
        // 禁用 IM 推送服务(PushService/InnerService): 切断开机 ANR 首环
        try {
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", lp.classLoader,
                    "startService", android.content.Intent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            blockPushStart(param);
                        }
                    });
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", lp.classLoader,
                    "startForegroundService", android.content.Intent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            blockPushStart(param);
                        }
                    });
        } catch (Throwable ignored) {
        }
        XposedBridge.log(TAG + ": push service block installed");
        // 直接拦截 PushServiceManager 的启动/绑定方法(e)
        try {
            int nh = 0;
            for (String nm : new String[]{"com.xtc.hppc.cmt", "com.xtc.i3launcher.cmt"}) {
                Class<?> cc = null;
                try {
                    cc = XposedHelpers.findClass(nm, lp.classLoader);
                } catch (Throwable ignored) {
                    continue;
                }
                for (final java.lang.reflect.Method m : cc.getDeclaredMethods()) {
                    if (!"e".equals(m.getName())) continue;
                    if (m.getParameterTypes().length != 0) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (sSystemCtx != null && Settings.Global.getInt(
                                        sSystemCtx.getContentResolver(),
                                        KEY_DISABLE_PUSH, 1) != 1) {
                                    return;
                                }
                                param.setResult(null);
                                XposedBridge.log(TAG + ": push cmt.e skipped");
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    nh++;
                }
            }
            XposedBridge.log(TAG + ": push cmt hooks x" + nh);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": push cmt hook failed: " + t);
        }
        // 同时阻断 bindService(bind 也会拉起 PushService)
        try {
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", lp.classLoader,
                    "bindService", android.content.Intent.class,
                    android.content.ServiceConnection.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (sSystemCtx != null && Settings.Global.getInt(
                                        sSystemCtx.getContentResolver(),
                                        KEY_DISABLE_PUSH, 1) != 1) {
                                    return;
                                }
                                android.content.Intent it =
                                        (android.content.Intent) param.args[0];
                                if (it == null || it.getComponent() == null) return;
                                String cls = it.getComponent().getClassName();
                                if (cls != null && (cls.contains("PushService")
                                        || cls.contains("InnerService"))) {
                                    param.setResult(Boolean.FALSE);
                                    XposedBridge.log(TAG + ": push bind blocked " + cls);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": push bind block installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": push bind block failed: " + t);
        }
        // 壁纸服务裁剪: 阻止 XTC 重新设置壁纸/拉起壁纸引擎
        try {
            int nb = 0;
            for (String nm : new String[]{"com.xtc.hppc.bbu", "com.xtc.i3launcher.bbu"}) {
                Class<?> bc = null;
                try {
                    bc = XposedHelpers.findClass(nm, lp.classLoader);
                } catch (Throwable ignored) {
                    continue;
                }
                for (final java.lang.reflect.Method m : bc.getDeclaredMethods()) {
                    if (!"a".equals(m.getName())) continue;
                    if (m.getParameterTypes().length != 0) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(null);
                            XposedBridge.log(TAG + ": wallpaper engine start blocked");
                        }
                    });
                    nb++;
                }
            }
            XposedBridge.log(TAG + ": wallpaper trim hooks x" + nb);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": wallpaper trim failed: " + t);
        }

        // 拦截启动 com.xtc.xws 的壁纸服务
        try {
            XposedHelpers.findAndHookMethod("android.app.ContextImpl", lp.classLoader,
                    "startService", android.content.Intent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                android.content.Intent it = (android.content.Intent) param.args[0];
                                if (it != null && it.getComponent() != null
                                        && "com.xtc.xws".equals(
                                                it.getComponent().getPackageName())) {
                                    param.setResult(null);
                                    XposedBridge.log(TAG + ": blocked xws service");
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": xws block installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": xws block failed: " + t);
        }
        sLauncherCl = lp.classLoader;
        // XTC 的锁屏/充电窗口(type 2002, 320x360, gravity TOP|LEFT)没有
        // FLAG_LAYOUT_IN_SCREEN, 会被状态栏 inset 下移(实测 y=30), 顶部露出
        // 后面的 launcher 界面 -> 「顶上空着一条」。这里给它补上该 flag。
        try {
            Class<?> wmi = XposedHelpers.findClass(
                    "android.view.WindowManagerImpl", lp.classLoader);
            int n = 0;
            for (Method m : wmi.getDeclaredMethods()) {
                if (!"addView".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 2 || p[0] != View.class
                        || !ViewGroup.LayoutParams.class.isAssignableFrom(p[1])) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object o = param.args[1];
                            if (!(o instanceof WindowManager.LayoutParams)) return;
                            WindowManager.LayoutParams w = (WindowManager.LayoutParams) o;
                            if (w.type == 2002 && w.gravity == 0x33
                                    && w.width >= 300 && w.height >= 340) {
                                w.flags |= 0x100; // FLAG_LAYOUT_IN_SCREEN
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": keyguard window fullscreen hooked x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": keyguard window hook failed: " + t);
        }
        // 移除桌面「小组件 / 消息页」: 过滤 DynamicFragmentAdapter 的页面列表
        try {
            Class<?> dfa = XposedHelpers.findClass(
                    "com.xtc.common.resource.base.DynamicFragmentAdapter", lp.classLoader);
            Method setList = null;
            for (Method m : dfa.getDeclaredMethods()) {
                if (!"a".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 1) continue;
                if (!java.util.List.class.isAssignableFrom(m.getParameterTypes()[0])) continue;
                setList = m;
                break;
            }
            if (setList == null) {
                XposedBridge.log(TAG + ": launcher page filter: setter not found");
            } else {
                XposedBridge.hookMethod(setList, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object a0 = param.args[0];
                            if (!(a0 instanceof java.util.List)) return;
                            Context c = sLauncherCtx;
                            if (c == null) c = currentAppCtx();
                            if (c == null) return;
                            java.util.List list = (java.util.List) a0;
                            StringBuilder sbp = new StringBuilder();
                            for (Object p : list) {
                                sbp.append(p.getClass().getSimpleName()).append(" ");
                            }
                            XposedBridge.log(TAG + ": launcher pages [" + sbp + "]");
                            java.util.Iterator it = list.iterator();
                            while (it.hasNext()) {
                                Object o = it.next();
                                String cn = o.getClass().getSimpleName();
                                boolean keep = "OSContactFragment".equals(cn)
                                        || "ContactFragment".equals(cn)
                                        || "ClockFragment".equals(cn)
                                        || "AppFragment".equals(cn);
                                if (!keep && Settings.Global.getInt(c.getContentResolver(), KEY_HIDE_OTHER_PAGES, 0) != 1) {
                                    keep = true;
                                }
                                if (!keep) {
                                    it.remove();
                                    XposedBridge.log(TAG + ": launcher page removed " + cn);
                                }
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": launcher page filter failed: " + t);
                        }
                    }
                });
                XposedBridge.log(TAG + ": launcher page filter hooked");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": launcher page filter hook failed: " + t);
        }

        
        // 捕获页面 ViewPager 的适配器
        try {
            Class<?> vp = XposedHelpers.findClass("android.support.v4.view.ViewPager", lp.classLoader);
            int nh = 0;
            for (Method m : vp.getDeclaredMethods()) {
                if (!"setAdapter".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 1) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object a = param.args[0];
                            if (a == null) return;
                            if (!a.getClass().getName().contains("DynamicFragmentAdapter")) return;
                            sPageAdapter = a;
                            registerPageChangeListener(param.thisObject, lp);
                            hookPageScrolled(lp);
                            for (java.lang.reflect.Field fld : a.getClass().getDeclaredFields()) {
                                if (java.util.List.class.isAssignableFrom(fld.getType())) {
                                    fld.setAccessible(true);
                                    sPageListField = fld;
                                    break;
                                }
                            }
                            XposedBridge.log(TAG + ": page adapter captured");
                        } catch (Throwable ignored) {
                        }
                    }
                });
                nh++;
            }
            XposedBridge.log(TAG + ": ViewPager.setAdapter hooked=" + nh);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": capture page adapter failed: " + t);
        }
        
        // 轻量页面重应用: 仅在页数与过滤结果不一致时刷新
        try {
            final Class<?> ha = XposedHelpers.findClass(
                    "com.xtc.i3launcher.module.home.view.activity.HomeActivity", lp.classLoader);
            XposedHelpers.findAndHookMethod(ha, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        installFace((android.app.Activity) param.thisObject);
                        final android.app.Activity act0 = (android.app.Activity) param.thisObject;
                        applyPageTransparency(act0, sLauncherCtx);
                        applyTransparencyNow(act0);
                        installPageTransparencyObserver(act0);
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        applyPageTransparency(act0, sLauncherCtx);
                                    }
                                }, 1500);
                        final Context c = sLauncherCtx;
                        if (c == null) return;
                        if (Settings.Global.getInt(c.getContentResolver(),
                                KEY_HIDE_OTHER_PAGES, 0) != 1) return;
                        new android.os.Handler(android.os.Looper.getMainLooper())
                                .postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            Object ad = sPageAdapter;
                                            if (ad == null) return;
                                            java.util.List src =
                                                    (java.util.List) XposedHelpers.callMethod(ad, "a");
                                            java.util.List<Object> f2 = filteredPages(src, c);
                                            if (src == null || src.size() != f2.size()) {
                                                XposedHelpers.callMethod(ad, "a", f2);
                                                XposedBridge.log(TAG + ": pages re-applied " + f2.size());
                                            }
                                        } catch (Throwable t) {
                                            XposedBridge.log(TAG + ": page re-apply failed: " + t);
                                        }
                                    }
                                }, 1500);
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + ": HomeActivity.onResume hooked (light)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": home resume hook failed: " + t);
        }
        // 诊断: 每次 Fragment onResume 打印类名(定位联系人页真实适配器)
        try {
            XposedHelpers.findAndHookMethod("android.support.v4.app.Fragment", lp.classLoader,
                    "onResume", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                XposedBridge.log(TAG + ": fragmentResume "
                                        + param.thisObject.getClass().getSimpleName());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fragment resume hook failed: " + t);
        }
        // 编辑模式: 在联系人页加一个「删除联系人」入口
        try {
            Class<?> frag3 = null;
            for (String nm : new String[]{
                    "com.xtc.i3launcher.other.newContact.view.OSContactFragment",
                    "com.xtc.hppc.other.newContact.view.OSContactFragment"}) {
                try {
                    frag3 = XposedHelpers.findClass(nm, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (frag3 != null) {
                for (Method m : frag3.getDeclaredMethods()) {
                    if (!m.getName().toLowerCase().contains("editmode")) continue;
                    if (m.getParameterTypes().length != 1) continue;
                    if (m.getParameterTypes()[0] != boolean.class) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                boolean on = (Boolean) param.args[0];
                                View fv = (View) XposedHelpers.callMethod(param.thisObject, "getView");
                                if (fv == null) return;
                                ViewGroup root = (ViewGroup) fv;
                                Object tag = root.getTag(0x5A380004);
                                if (on) {
                                    if (tag != null) return;
                                    TextView btn = new TextView(root.getContext());
                                    btn.setText("删除联系人");
                                    btn.setTextColor(0xFFFFFFFF);
                                    btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11);
                                    btn.setGravity(android.view.Gravity.CENTER);
                                    btn.setBackgroundColor(0xCCE53935);
                                    int w = (int) (root.getContext().getResources()
                                            .getDisplayMetrics().density * 70);
                                    int h = (int) (root.getContext().getResources()
                                            .getDisplayMetrics().density * 26);
                                    android.widget.FrameLayout.LayoutParams lp =
                                            new android.widget.FrameLayout.LayoutParams(w, h);
                                    lp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
                                    lp.bottomMargin = (int) (root.getContext().getResources()
                                            .getDisplayMetrics().density * 8);
                                    btn.setLayoutParams(lp);
                                    btn.setOnClickListener(new View.OnClickListener() {
                                        @Override
                                        public void onClick(View v) {
                                            showDeletePicker(v.getContext());
                                        }
                                    });
                                    root.addView(btn);
                                    root.setTag(0x5A380004, btn);
                                    XposedBridge.log(TAG + ": delete entry added");
                                } else if (tag != null) {
                                    root.removeView((View) tag);
                                    root.setTag(0x5A380004, null);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": delete entry failed: " + t);
                            }
                        }
                    });
                    XposedBridge.log(TAG + ": edit mode hooked " + m.getName());
                    break;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": edit mode hook failed: " + t);
        }
        // 联系人磁贴左上角「-」删除(网格适配器)
        try {
            Class<?> cxjA = null;
            for (String nm2 : new String[]{
                    "com.xtc.i3launcher.cxj$a", "com.xtc.hppc.cxj$a"}) {
                try {
                    cxjA = XposedHelpers.findClass(nm2, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (cxjA != null) {
                int hn2 = 0;
                for (final Method m : cxjA.getDeclaredMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length != 2 || p[1] != int.class) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object holder = param.args[0];
                                View item = (View) XposedHelpers.getObjectField(holder, "itemView");
                                if (item == null || !(item instanceof android.view.ViewGroup)) return;
                                android.view.ViewGroup vg = (android.view.ViewGroup) item;
                                if (vg.getTag(0x5A380005) != null) return;
                                String text = findText(vg, 0);
                                if (sInsetLogCount < 60) {
                                    sInsetLogCount++;
                                    XposedBridge.log(TAG + ": tile text=" + text);
                                }
                                if (text == null) return;
                                final String num = sNameToNumber.get(text.trim());
                                if (num == null) return;
                                final Context c = sLauncherCtx;
                                if (c == null) return;
                                TextView del = new TextView(c);
                                del.setText("−");
                                del.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
                                del.setTextColor(0xFFFFFFFF);
                                del.setGravity(android.view.Gravity.CENTER);
                                del.setBackgroundColor(0xCCE53935);
                                int s = (int) (c.getResources().getDisplayMetrics().density * 20);
                                del.setLayoutParams(new android.view.ViewGroup.LayoutParams(s, s));
                                del.setOnClickListener(new View.OnClickListener() {
                                    @Override
                                    public void onClick(final View v) {
                                        new android.app.AlertDialog.Builder(c)
                                                .setMessage("删除联系人?")
                                                .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                                                    @Override
                                                    public void onClick(android.content.DialogInterface d, int w) {
                                                        deleteSystemContact(c, num);
                                                        ((View) v.getParent()).setVisibility(View.GONE);
                                                    }
                                                })
                                                .setNegativeButton("取消", null)
                                                .show();
                                    }
                                });
                                vg.addView(del);
                                vg.setTag(0x5A380005, del);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    hn2++;
                }
                XposedBridge.log(TAG + ": contact tile hooks=" + hn2);
            } else {
                XposedBridge.log(TAG + ": cxj$a not found");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": contact tile hook failed: " + t);
        }
                ensureContactsObserver(sLauncherCtx);

        // XTC 添加联系人页面: 保存后自动关闭
        try {
            Class<?> app = null;
            for (String nm : new String[]{
                    "com.xtc.i3launcher.other.newContact.view.AppendContactActivity",
                    "com.xtc.hppc.other.newContact.view.AppendContactActivity"}) {
                try {
                    app = XposedHelpers.findClass(nm, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (app != null) {
                XposedHelpers.findAndHookMethod(app, "onCreate", android.os.Bundle.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                sAppendActivity = param.thisObject;
                            }
                        });
                XposedBridge.log(TAG + ": append contact activity hooked");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": append contact activity hook failed: " + t);
        }
        // 联系人页创建时注册 observer(确保有 Context)
        try {
            Class<?> frag = null;
            for (String nm : new String[]{
                    "com.xtc.i3launcher.other.newContact.view.OSContactFragment",
                    "com.xtc.hppc.other.newContact.view.OSContactFragment"}) {
                try {
                    frag = XposedHelpers.findClass(nm, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (frag != null) {
                XposedHelpers.findAndHookMethod(frag, "onCreateView",
                        android.view.LayoutInflater.class, android.view.ViewGroup.class,
                        android.os.Bundle.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    Object v = param.getResult();
                                    if (v instanceof View) {
                                        ensureContactsObserver(((View) v).getContext());
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                XposedBridge.log(TAG + ": contacts fragment onCreateView hooked");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": contacts onCreateView hook failed: " + t);
        }
        // 全局伪装已登录/已绑定
        try {
            Class<?> ga = findAny(lp.classLoader,
                    "com.xtc.initservice.net.watch.bean.GeniusAccount",
                    "com.xtc.i3launcher.net.watch.bean.GeniusAccount");
            if (ga != null) {
                XposedHelpers.findAndHookMethod(ga, "getIsLogin", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Context c = sLauncherCtx;
                            if (c != null && Settings.Global.getInt(c.getContentResolver(),
                                    KEY_FAKE_LOGIN, 0) == 1) {
                                param.setResult(1);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + ": GeniusAccount.getIsLogin hooked");
            } else {
                XposedBridge.log(TAG + ": GeniusAccount not found");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fake login hook failed: " + t);
        }
        try {
            Class<?> biiC = findAny(lp.classLoader,
                    "com.xtc.i3launcher.bii", "com.xtc.hppc.bii");
            if (biiC != null) {
                for (java.lang.reflect.Field fld : biiC.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(fld.getModifiers())) continue;
                    if (fld.getType() != boolean.class) continue;
                    fld.setAccessible(true);
                    sBiiField = fld;
                    break;
                }
                if (sBiiField != null) {
                    Context c0 = sLauncherCtx;
                    if (c0 != null && Settings.Global.getInt(c0.getContentResolver(),
                            KEY_FAKE_LOGIN, 0) == 1) {
                        sBiiField.setBoolean(null, true);
                    }
                    XposedBridge.log(TAG + ": bii bind field hooked " + sBiiField.getName());
                }
                int hb = 0;
                for (final Method bm : biiC.getDeclaredMethods()) {
                    if (!java.lang.reflect.Modifier.isStatic(bm.getModifiers())) continue;
                    if (bm.getParameterTypes().length != 0) continue;
                    if (bm.getReturnType() != boolean.class) continue;
                    XposedBridge.hookMethod(bm, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Context c = sLauncherCtx;
                                if (c != null && Settings.Global.getInt(c.getContentResolver(),
                                        KEY_FAKE_LOGIN, 0) == 1) {
                                    param.setResult(Boolean.TRUE);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    hb++;
                }
                XposedBridge.log(TAG + ": bii static boolean methods hooked=" + hb);
            } else {
                XposedBridge.log(TAG + ": bii not found");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": bind hook failed: " + t);
        }
        try {
            Class<?> bs = findAny(lp.classLoader,
                    "com.xtc.initservice.serve.impl.BindStateServiceImpl",
                    "com.xtc.i3launcher.service.impl.BindStateServiceImpl");
            if (bs != null) {
                XposedHelpers.findAndHookMethod(bs, "isBind", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Context c = sLauncherCtx;
                            if (c != null && Settings.Global.getInt(c.getContentResolver(),
                                    KEY_FAKE_LOGIN, 0) == 1) {
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + ": BindStateServiceImpl.isBind hooked");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": bind state hook failed: " + t);
        }
        // 联系人页改用系统通讯录
        try {
            Class<?> cii = XposedHelpers.findClass("com.xtc.i3launcher.cii", lp.classLoader);
            boolean hooked = false;
            for (Method m : cii.getDeclaredMethods()) {
                if (!"a".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 2) continue;
                if (!java.util.List.class.isAssignableFrom(p[0]) || p[1] != boolean.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Context c = sLauncherCtx;
                            if (c == null) return;
                            if (Settings.Global.getInt(c.getContentResolver(),
                                    KEY_SYSTEM_CONTACTS, 1) != 1) return;
                            java.util.List<Object> sys = buildSystemContacts(c);
                            param.args[0] = sys;
                            XposedBridge.log(TAG + ": system contacts injected " + sys.size());
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": system contacts inject failed: " + t);
                        }
                    }
                });
                hooked = true;
                break;
            }
            XposedBridge.log(TAG + ": contacts adapter hooked=" + hooked);
} catch (Throwable t) {
            XposedBridge.log(TAG + ": contacts adapter hook failed: " + t);
        }

        // 添加联系人写入系统通讯录
        try {
            Class<?> cio = XposedHelpers.findClass("com.xtc.i3launcher.cio", lp.classLoader);
            boolean hk = false;
            for (Method m : cio.getDeclaredMethods()) {
                if (!"a".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 2) continue;
                if (p[0] != String.class || p[1] != String.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Context c = sLauncherCtx;
                            if (c == null) return;
                            if (Settings.Global.getInt(c.getContentResolver(),
                                    KEY_SYSTEM_CONTACTS, 1) != 1) return;
                            insertSystemContact(c, (String) param.args[0], (String) param.args[1]);
                            final Object act = sAppendActivity;
                            if (act != null) {
                                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                        new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    XposedHelpers.callMethod(act, "finish");
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                        }, 600);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": add contact hook failed: " + t);
                        }
                    }
                });
                hk = true;
                break;
            }
            XposedBridge.log(TAG + ": add contact -> system hooked=" + hk);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": add contact hook failed: " + t);
        }
        // 捕获联系人列表适配器
        try {
            Class<?> rv = XposedHelpers.findClass(
                    "android.support.v7.widget.RecyclerView", lp.classLoader);
            boolean hk = false;
            for (Method m : rv.getDeclaredMethods()) {
                if (!"setAdapter".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 1) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object a = param.args[0];
                            if (a != null && a.getClass().getName().contains("cii")) {
                                sContactsAdapter = a;
                                XposedBridge.log(TAG + ": contacts adapter captured");
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                hk = true;
            }
            XposedBridge.log(TAG + ": setAdapter hooked=" + hk);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": capture contacts adapter failed: " + t);
        }
        
        // 联系人 presenter: 用系统通讯录替换输入列表
        try {
            Class<?> chc = null;
            for (String nm : new String[]{
                    "com.xtc.i3launcher.chc", "com.xtc.hppc.chc"}) {
                try {
                    chc = XposedHelpers.findClass(nm, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (chc == null) {
                XposedBridge.log(TAG + ": presenter chc not found");
            } else {
                int hn = 0;
                for (Method m : chc.getDeclaredMethods()) {
                    if (!"a".equals(m.getName())) continue;
                    if (m.getParameterTypes().length != 1) continue;
                    if (!java.util.List.class.isAssignableFrom(m.getParameterTypes()[0])) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Context c = sLauncherCtx;
                                if (c == null) return;
                                if (Settings.Global.getInt(c.getContentResolver(),
                                        KEY_SYSTEM_CONTACTS, 1) != 1) return;
                                param.args[0] = buildSystemContacts(c);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    hn++;
                }
                XposedBridge.log(TAG + ": contacts presenter hooked=" + hn);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": contacts presenter hook failed: " + t);
        }

        // 绑定状态属性: 伪装为已绑定
        try {
            Class<?> sp = null;
            for (String nm : new String[]{
                    "com.xtc.ultraframework.os.SystemProperties",
                    "android.os.SystemProperties"}) {
                try {
                    sp = XposedHelpers.findClass(nm, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (sp != null) {
                for (final Method m : sp.getDeclaredMethods()) {
                    if (!"getBoolean".equals(m.getName())) continue;
                    if (m.getParameterTypes().length != 2) continue;
                    if (m.getParameterTypes()[0] != String.class) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                String key = (String) param.args[0];
                                if (key == null || !key.contains("bindstatus")) return;
                                Context c = sLauncherCtx;
                                if (c != null && Settings.Global.getInt(c.getContentResolver(),
                                        KEY_FAKE_LOGIN, 0) == 1) {
                                    param.setResult(Boolean.TRUE);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
                XposedBridge.log(TAG + ": SystemProperties.getBoolean hooked");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": bind property hook failed: " + t);
        }
        // 联系人在编辑模式下长按删除
        try {
            Class<?> cii2 = XposedHelpers.findClass("com.xtc.i3launcher.cii", lp.classLoader);
            for (final Method m : cii2.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 2 || p[1] != int.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(final MethodHookParam param) {
                        try {
                            final Context c = sLauncherCtx;
                            if (c == null) return;
                            if (sInsetLogCount < 80) {
                                sInsetLogCount++;
                                Object h = param.args[0];
                                View iv = (View) XposedHelpers.getObjectField(h, "itemView");
                                XposedBridge.log(TAG + ": bind " + h.getClass().getSimpleName()
                                        + " pos=" + param.args[1]
                                        + " viewGroup=" + (iv instanceof android.view.ViewGroup));
                            }
                            View item = (View) XposedHelpers.getObjectField(param.args[0], "itemView");
                            if (item == null) return;
                            final Object adapter = param.thisObject;
                            final int pos = (Integer) param.args[1];
                            addDeleteButton(c, item, adapter, pos);
                            item.setOnLongClickListener(new View.OnLongClickListener() {
                                @Override
                                public boolean onLongClick(View v) {
                                    try {
                                        Object bean = XposedHelpers.callMethod(adapter, "m2991a", pos);
                                        if (bean == null) return false;
                                        Object dbc = XposedHelpers.callMethod(bean, "m2368a");
                                        final String name = (String) XposedHelpers.callMethod(dbc, "getSalutation");
                                        final String number = (String) XposedHelpers.callMethod(dbc, "getMobileNumber");
                                        if (number == null || number.length() == 0) return false;
                                        new android.app.AlertDialog.Builder(c)
                                                .setMessage("删除联系人 " + (name != null ? name : number) + " ?")
                                                .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                                                    @Override
                                                    public void onClick(android.content.DialogInterface d, int w) {
                                                        deleteSystemContact(c, number);
                                                        try {
                                                            java.util.List<Object> sys = buildSystemContacts(c);
                                                            XposedHelpers.callMethod(adapter, "a", sys, false);
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                })
                                                .setNegativeButton("取消", null)
                                                .show();
                                        return true;
                                    } catch (Throwable t) {
                                        XposedBridge.log(TAG + ": delete contact dialog failed: " + t);
                                        return false;
                                    }
                                }
                            });
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + ": contact row hooked " + m.getName());
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": contact row hook failed: " + t);
        }

        // 编辑模式状态
        try {
            Class<?> frag2 = null;
            for (String nm : new String[]{
                    "com.xtc.i3launcher.other.newContact.view.OSContactFragment",
                    "com.xtc.hppc.other.newContact.view.OSContactFragment"}) {
                try {
                    frag2 = XposedHelpers.findClass(nm, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (frag2 != null) {
                for (Method m : frag2.getDeclaredMethods()) {
                    if (!m.getName().toLowerCase().contains("editmode")) continue;
                    if (m.getParameterTypes().length != 1) continue;
                    if (m.getParameterTypes()[0] != boolean.class) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            sEditMode = (Boolean) param.args[0];
                            XposedBridge.log(TAG + ": edit mode = " + sEditMode);
                        }
                    });
                    XposedBridge.log(TAG + ": edit mode hooked " + m.getName());
                    break;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": edit mode hook failed: " + t);
        }
        
        // 真正决定"能不能下拉"的是 FrameViewGroup.setForbidPullDown:
        //   onTouchEvent 里 (f2 >= j && !forbidPullDown) 才允许下拉。
        // 真实类名是 com.xtc.i3launcher.module.home.page.widget.FrameViewGroup
        try {
            XposedHelpers.findAndHookMethod(
                    "com.xtc.i3launcher.module.home.page.widget.FrameViewGroup", lp.classLoader,
                    "setForbidPullDown", boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                sFrameViewGroup = new WeakReference<Object>(param.thisObject);
                                registerBlockObserver(param.thisObject);
                                if (launcherNativeEnabled(param.thisObject)) {
                                    // 桌面用原生控制中心: 必须放行 XTC 的下拉手势
                                    param.args[0] = Boolean.FALSE;
                                } else if (blockXtcEnabled(param.thisObject)) {
                                    param.args[0] = Boolean.TRUE;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": FrameViewGroup.setForbidPullDown hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook FrameViewGroup failed: " + t);
        }

        // 桌面下拉 -> 原生(Android)控制中心:
        //   XTC 下拉进入 state=1(PULL_DOWN_OPEN_ING) 时拦掉它自己的动画,
        //   改为调用 statusbar 服务展开系统控制中心(不再展开我们注入的状态栏)。
        try {
            Class<?> fvg = XposedHelpers.findClass(
                    "com.xtc.i3launcher.module.home.page.widget.FrameViewGroup", lp.classLoader);
            int hooked = 0;
            for (Method m : fvg.getDeclaredMethods()) {
                if (!"setFrameViewState".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 || p[0] != int.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            int state = (Integer) param.args[0];
                            if (state != 1) return; // 1 = PULL_DOWN_OPEN_ING
                            if (!launcherNativeEnabled(param.thisObject)) return;
                            param.setResult(null); // 阻止 XTC 进入自己的下拉状态
                            long now = System.currentTimeMillis();
                            if (now - sLastLauncherExpand < 800) return;
                            sLastLauncherExpand = now;
                            final Context ctx = (Context) XposedHelpers.callMethod(
                                    param.thisObject, "getContext");
                            // 手势还没结束时展开面板会被面板当成收起手势, 延后一点再展开
                            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    expandSystemPanel(ctx);
                                }
                            }, 260);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                hooked++;
            }
            XposedBridge.log(TAG + ": FrameViewGroup.setFrameViewState hooked x" + hooked);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook setFrameViewState failed: " + t);
        }

        // 桌面前后台标记: 供 SystemUI 侧在桌面时隐藏注入栏(窗口高度 0)
        try {
            Class<?> ha = XposedHelpers.findClass(
                    "com.xtc.i3launcher.module.home.view.activity.HomeActivity", lp.classLoader);
            for (Method m : ha.getDeclaredMethods()) {
                String name = m.getName();
                if (!"onResume".equals(name) && !"onPause".equals(name)) continue;
                final boolean fg = "onResume".equals(name);
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Context ctx = (Context) param.thisObject;
                            Settings.Global.putInt(ctx.getContentResolver(),
                                    KEY_LAUNCHER_FG, fg ? 1 : 0);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
            XposedBridge.log(TAG + ": HomeActivity onResume/onPause hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook HomeActivity failed: " + t);
        }

        // 兼容旧入口(若某些版本仍有该方法)
        try {
            Class<?> pdf = XposedHelpers.findClass("com.xtc.i3launcher.frame.PullDownFragment", lp.classLoader);
            int n = 0;
            for (Method m : pdf.getDeclaredMethods()) {
                if (!"setForbidPullDown".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (blockXtcEnabled(param.thisObject) && param.args.length > 0) {
                                param.args[0] = Boolean.TRUE;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            if (n > 0) XposedBridge.log(TAG + ": PullDownFragment hooked x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook PullDownFragment failed: " + t);
        }
    }

    // launcher 侧设置缓存: 每次调用都查 Settings 有较大开销, 缓存 2 秒
    private static volatile int sBlockXtcCache = -1;
    private static volatile long sBlockXtcCacheAt = 0;
    private static volatile int sNativeCache = -1;
    private static volatile long sNativeCacheAt = 0;

    private static boolean launcherNativeEnabled(Object view) {
        long now = System.currentTimeMillis();
        if (sNativeCache >= 0 && now - sNativeCacheAt < 2000) {
            return sNativeCache == 1;
        }
        int v = 1;
        try {
            Context ctx = (Context) XposedHelpers.callMethod(view, "getContext");
            if (ctx != null) {
                v = Settings.Global.getInt(ctx.getContentResolver(), KEY_LAUNCHER_NATIVE, 1);
            }
        } catch (Throwable t) {
            v = 1;
        }
        sNativeCache = v;
        sNativeCacheAt = now;
        return v == 1;
    }

    /** 直接展开系统(Android)控制中心, 不经过我们注入的状态栏 */
    private static void expandSystemPanel(Context ctx) {
        if (ctx == null) return;
        try {
            Object sm = ctx.getSystemService("statusbar");
            try {
                XposedHelpers.callMethod(sm, "expandNotificationsPanel");
            } catch (Throwable t1) {
                XposedHelpers.callMethod(sm, "expandPanels");
            }
            XposedBridge.log(TAG + ": launcher pull-down -> system panel");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": launcher expandPanel failed: " + t);
        }
    }

    private static boolean blockXtcEnabled(Object view) {
        long now = System.currentTimeMillis();
        if (sBlockXtcCache >= 0 && now - sBlockXtcCacheAt < 2000) {
            return sBlockXtcCache == 1;
        }
        int v = 1;
        try {
            Context ctx = (Context) XposedHelpers.callMethod(view, "getContext");
            if (ctx != null) {
                v = Settings.Global.getInt(ctx.getContentResolver(), KEY_BLOCK_XTC, 1);
            }
        } catch (Throwable t) {
            v = 1; // 读不到配置时按开启处理
        }
        sBlockXtcCache = v;
        sBlockXtcCacheAt = now;
        return v == 1;
    }

    /** 注册设置监听: 开关切换后立即应用到 launcher(无需重启) */
    private static void registerBlockObserver(Object viewGroup) {
        if (sBlockObserverReady) return;
        try {
            Context ctx = (Context) XposedHelpers.callMethod(viewGroup, "getContext");
            if (ctx == null) return;
            Context app = ctx.getApplicationContext();
            if (app == null) app = ctx;
            sLauncherCtx = app;
            sBlockObserverReady = true;
            ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    applyBlockSetting();
                }
            };
            app.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(KEY_BLOCK_XTC), false, observer);
            applyBlockSetting();
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": register block observer failed: " + t);
        }
    }

    private static void applyBlockSetting() {
        Object vg = sFrameViewGroup.get();
        Context ctx = sLauncherCtx;
        if (vg == null || ctx == null) return;
        try {
            boolean block = Settings.Global.getInt(ctx.getContentResolver(), KEY_BLOCK_XTC, 1) == 1;
            XposedHelpers.callMethod(vg, "setForbidPullDown", block);
            sBlockXtcCache = block ? 1 : 0;
            sBlockXtcCacheAt = System.currentTimeMillis();
            XposedBridge.log(TAG + ": launcher pull-down blocked=" + block);
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- Settings 侧: 偏好加载兜底 ---------------- */

    /**
     * 该 ROM 的「默认应用」页(Lineage AdvancedAppsActivity)里有一个
     * LineagePartsPreference(part=weather_settings), 但 ROM 没有这个部件,
     * 构造函数抛 "Part not found", 导致整页 inflate 失败、Settings 崩溃。
     * 这里在 PreferenceInflater.createItem 上兜底: 构造失败就放一个隐藏的空 Preference。
     */
    /** 增大对话框底部按钮高度与字号 */
    private static void enlargeDialogButtons(android.view.View v, int depth) {
        if (v == null || depth > 10) return;
        try {
            String cn = v.getClass().getName();
            if (v instanceof android.widget.Button || cn.endsWith("Button")) {
                android.view.ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp != null && lp.height < 64) {
                    lp.height = 64;
                    v.setLayoutParams(lp);
                }
                if (v instanceof android.widget.TextView) {
                    ((android.widget.TextView) v).setTextSize(16);
                }
                v.setPadding(8, 8, 8, 8);
            }
        } catch (Throwable ignored) {
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                enlargeDialogButtons(g.getChildAt(i), depth + 1);
            }
        }
    }
    /** 把对话框内文字/单选圆圈改为黑色 */
    private static void blackenDialog(android.view.View v, int depth) {
        if (v == null || depth > 10) return;
        try {
            if (v instanceof android.widget.TextView) {
                ((android.widget.TextView) v).setTextColor(0xFF000000);
            }
            if (v instanceof android.widget.CompoundButton) {
                ((android.widget.CompoundButton) v).setButtonTintList(
                        android.content.res.ColorStateList.valueOf(0xFF000000));
            }
        } catch (Throwable ignored) {
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                blackenDialog(g.getChildAt(i), depth + 1);
            }
        }
    }
    /** 全局: 应用内子窗口(dialog 型 ty=2)超屏时限宽/限高+滚动 */

    /** 全局: 所有 ty=2 窗口若超出屏幕, 缩放并重新定位到屏幕内 */

    /** 单应用: 超大对话框适配 320x360 屏幕(限宽/限高+内部滚动) */

    /** 临时诊断: 记录淘宝进程内新增的大尺寸视图类名 */
    /** 小屏弹窗适配只对指定应用生效 */

    /** 单应用: 应用内 addContentView 自定义浮层超屏时限高+滚动 */

    /** 单应用: 子窗口(dialog/popup 型)超屏时限宽/限高+内部滚动 */


    /** 修复 Settings 弹窗白底白字: 对话框窗口背景改为深色 */
    private void hookSettingsDialogs(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> dlg = XposedHelpers.findClass("android.app.Dialog", lp.classLoader);
            XposedHelpers.findAndHookMethod(dlg, "show", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        android.app.Dialog d = (android.app.Dialog) param.thisObject;
                        android.view.Window w = d.getWindow();
                        if (w == null) return;
                        String pkg = d.getContext().getPackageName();
                        if (pkg == null) return;
                        if (pkg.startsWith("com.android.settings")
                                || pkg.startsWith("org.lineageos.lineagesettings")) {
                            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF303030));
                            final android.view.View dv = w.getDecorView();
                            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xB0000000));
                            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                            w.setDimAmount(0.75f);
                            if (dv != null) {
                                dv.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        blackenDialog(dv, 0);
                                        enlargeDialogButtons(dv, 0);
                                        try {
                                            android.view.WindowManager.LayoutParams lp2 = w.getAttributes();
                                            lp2.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
                                            lp2.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
                                            lp2.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                                            w.setAttributes(lp2);
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }, 150);
                            }
                            XposedBridge.log(TAG + ": settings dialog text black");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + ": settings dialog hook installed (" + lp.packageName + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": settings dialog hook failed: " + t);
        }
    }
    private void hookSettings(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> inflater = XposedHelpers.findClass(
                    "android.support.v7.preference.PreferenceInflater", lp.classLoader);
            Method target = null;
            for (Method m : inflater.getDeclaredMethods()) {
                if (!"createItem".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == String.class && p[1] == String[].class
                        && p[2] == android.util.AttributeSet.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                XposedBridge.log(TAG + ": PreferenceInflater.createItem not found");
                return;
            }
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                        if (sSettingsInvokeBroken) return;
                        try {
                            try {
                                Object pref0 = param.args[0];
                                String key0 = String.valueOf(XposedHelpers.callMethod(pref0, "getKey"));
                                String title0 = String.valueOf(XposedHelpers.callMethod(pref0, "getTitle"));
                                if ((key0 != null && key0.toLowerCase().contains("assist"))
                                        || (title0 != null && (title0.contains("助手") || title0.contains("语音")))) {
                                    XposedHelpers.callMethod(pref0, "setTitle", "默认软件包安装器");
                                    String inst = "com.android.packageinstaller";
                                    try {
                                        Object app0 = Class.forName("android.app.AndroidAppHelper")
                                                .getMethod("currentApplication").invoke(null);
                                        if (app0 != null) {
                                            android.content.pm.PackageManager pm0 =
                                                    ((Context) app0).getPackageManager();
                                            try {
                                                pm0.getPackageInfo("com.android.packageinstaller", 0);
                                            } catch (Throwable e1) {
                                                inst = "未找到安装器";
                                            }
                                        }
                                    } catch (Throwable ignoredN) {
                                    }
                                    XposedHelpers.callMethod(pref0, "setSummary", inst);
                                    XposedHelpers.callMethod(pref0, "setEnabled", Boolean.TRUE);
                                    try {
                                        android.content.Intent pi = new android.content.Intent(
                                                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                                        pi.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                        XposedHelpers.callMethod(pref0, "setFragment", (Object) null);
                                        XposedHelpers.callMethod(pref0, "setIntent", pi);
                                        ClassLoader cl0 = pref0.getClass().getClassLoader();
                                        Class<?> li = Class.forName(
                                                "android.support.v7.preference.Preference$OnPreferenceClickListener",
                                                false, cl0);
                                        Object proxy = java.lang.reflect.Proxy.newProxyInstance(cl0,
                                                new Class<?>[]{li}, new java.lang.reflect.InvocationHandler() {
                                                    @Override
                                                    public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                                                        try {
                                                            Object app = Class.forName("android.app.AndroidAppHelper")
                                                                    .getMethod("currentApplication").invoke(null);
                                                            if (app != null) {
                                                                android.content.Intent i2 = new android.content.Intent(
                                                                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                                                                i2.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                                                ((Context) app).startActivity(i2);
                                                                XposedBridge.log(TAG + ": installer row -> unknown sources (proxy)");
                                                            }
                                                        } catch (Throwable ignored) {
                                                        }
                                                        return "onPreferenceClick".equals(m.getName())
                                                                ? Boolean.TRUE : null;
                                                    }
                                                });
                                        XposedHelpers.callMethod(pref0, "setOnPreferenceClickListener", proxy);
                                    } catch (Throwable ignoredI) {
                                        XposedBridge.log(TAG + ": installer click proxy failed: " + ignoredI);
                                    }
                                    XposedBridge.log(TAG + ": assistant row -> package installer");
                                    param.setResult(null);
                                    return;
                                }
                            } catch (Throwable ignored0) {
                            }
                        Object pref = XposedBridge.invokeOriginalMethod(
                                param.method, param.thisObject, param.args);
                        param.setResult(pref);
                    } catch (UnsupportedOperationException uoe) {
                        sSettingsInvokeBroken = true;
                    } catch (Throwable t) {
                        try {
                            Context ctx = (Context) XposedHelpers.getObjectField(
                                    param.thisObject, "mContext");
                            Class<?> prefCls = XposedHelpers.findClass(
                                    "android.support.v7.preference.Preference",
                                    param.method.getDeclaringClass().getClassLoader());
                            Object stub = XposedHelpers.newInstance(prefCls, ctx);
                            XposedHelpers.callMethod(stub, "setVisible", false);
                            param.setResult(stub);
                            XposedBridge.log(TAG + ": preference stub for "
                                    + param.args[0] + " (cause: " + t.getMessage() + ")");
                        } catch (Throwable t2) {
                            XposedBridge.log(TAG + ": preference stub failed: " + t2);
                        }
                    }
                }
            });
            XposedBridge.log(TAG + ": PreferenceInflater.createItem guarded");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook settings failed: " + t);
        }

        // 助手相关控制器: search 服务缺失导致崩溃, 直接禁用相关偏好
        try {
            Class<?> assistUtils = XposedHelpers.findClass(
                    "com.android.internal.app.AssistUtils", lp.classLoader);
            for (final Method m : assistUtils.getDeclaredMethods()) {
                if (!"getAssistComponentForUser".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object r = XposedBridge.invokeOriginalMethod(
                                    param.method, param.thisObject, param.args);
                            param.setResult(r);
                        } catch (Throwable t) {
                            param.setResult(null);
                        }
                    }
                });
            }
            XposedBridge.log(TAG + ": AssistUtils guarded");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": AssistUtils hook failed: " + t);
        }
        try {
            Class<?> flash = XposedHelpers.findClass(
                    "com.android.settings.applications.assist.AssistFlashScreenPreferenceController",
                    lp.classLoader);
            for (Method fm : flash.getDeclaredMethods()) {
                if (!"isAvailable".equals(fm.getName())) continue;
                XposedBridge.hookMethod(fm, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.FALSE);
                    }
                });
            }
            XposedBridge.log(TAG + ": AssistFlashScreenPreferenceController disabled");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": assist flash hook failed: " + t);
        }
        // 默认应用页: 该行点击 -> 安装未知应用(允许其他应用安装 APK)
        try {
            Class<?> ctrl2 = XposedHelpers.findClass(
                    "com.android.settings.applications.defaultapps.DefaultAppPreferenceController",
                    lp.classLoader);
            int hn3 = 0;
            for (final Method m : ctrl2.getDeclaredMethods()) {
                if (!"handlePreferenceTreeClick".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 1) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object pref = param.args[0];
                            String key = String.valueOf(XposedHelpers.callMethod(pref, "getKey"));
                            String title = String.valueOf(XposedHelpers.callMethod(pref, "getTitle"));
                            if ((key != null && key.toLowerCase().contains("assist"))
                                    || (title != null && (title.contains("助手") || title.contains("语音")
                                    || title.contains("安装器")))) {
                                Object app = Class.forName("android.app.AndroidAppHelper")
                                        .getMethod("currentApplication").invoke(null);
                                if (app != null) {
                                    android.content.Intent i2 = new android.content.Intent(
                                            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                                    i2.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                    ((Context) app).startActivity(i2);
                                    XposedBridge.log(TAG + ": installer row -> unknown sources");
                                }
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                hn3++;
            }
            XposedBridge.log(TAG + ": default app click hooks=" + hn3);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": default app click hook failed: " + t);
        }
        // 助手默认应用控制器(子类) 点击拦截
        try {
            Class<?> ctrl3 = null;
            for (String nm3 : new String[]{
                    "com.android.settings.applications.defaultapps.AssistDefaultAppPreferenceController"}) {
                try {
                    ctrl3 = XposedHelpers.findClass(nm3, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (ctrl3 != null) {
                int hn4 = 0;
                for (final Method m : ctrl3.getDeclaredMethods()) {
                    if (!"handlePreferenceTreeClick".equals(m.getName())) continue;
                    if (m.getParameterTypes().length != 1) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object app = Class.forName("android.app.AndroidAppHelper")
                                        .getMethod("currentApplication").invoke(null);
                                if (app != null) {
                                    android.content.Intent i2 = new android.content.Intent(
                                            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                                    i2.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                    ((Context) app).startActivity(i2);
                                    XposedBridge.log(TAG + ": installer row -> unknown sources (sub)");
                                }
                                param.setResult(Boolean.TRUE);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    hn4++;
                }
                XposedBridge.log(TAG + ": assist controller click hooks=" + hn4);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": assist controller hook failed: " + t);
        }
        // 助手设置页 -> 自动跳转到「安装未知应用」
        try {
            Class<?> asst = null;
            for (String nm4 : new String[]{
                    "com.android.settings.applications.assist.AssistSettings",
                    "com.android.settings.applications.assist.AssistSettingsActivity"}) {
                try {
                    asst = XposedHelpers.findClass(nm4, lp.classLoader);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (asst != null) {
                XposedHelpers.findAndHookMethod(asst, "onResume", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object app = Class.forName("android.app.AndroidAppHelper")
                                    .getMethod("currentApplication").invoke(null);
                            if (app != null) {
                                showInstallerPicker((Context) app);
                                XposedHelpers.callMethod(param.thisObject, "finish");
                                XposedBridge.log(TAG + ": assist settings -> installer chooser");
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + ": AssistSettings hooked");
            } else {
                XposedBridge.log(TAG + ": AssistSettings not found");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": AssistSettings hook failed: " + t);
        }
        // 「默认应用」页里 "助手和语音输入" 行会通过 AssistUtils 取 search 服务,
        // 而该 ROM 没有 search 服务 -> ServiceNotFoundException -> 整页崩溃。
        // 这里兜底: 任何默认应用行刷新失败, 就把该行标成"不可用", 不让页面崩掉。
        try {
            Class<?> ctrl = XposedHelpers.findClass(
                    "com.android.settings.applications.defaultapps.DefaultAppPreferenceController",
                    lp.classLoader);
            Method update = null;
            for (Method m : ctrl.getDeclaredMethods()) {
                if (!"updateState".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 1) {
                    update = m;
                    break;
                }
            }
            if (update != null) {
                XposedBridge.hookMethod(update, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sSettingsInvokeBroken) return;
                        try {
                            try {
                                Object pref0 = param.args[0];
                                String key0 = String.valueOf(XposedHelpers.callMethod(pref0, "getKey"));
                                String title0 = String.valueOf(XposedHelpers.callMethod(pref0, "getTitle"));
                                if ((key0 != null && key0.toLowerCase().contains("assist"))
                                        || (title0 != null && (title0.contains("助手") || title0.contains("语音")))) {
                                    XposedHelpers.callMethod(pref0, "setTitle", "默认软件包安装器");
                                    String inst = "com.android.packageinstaller";
                                    try {
                                        Object app0 = Class.forName("android.app.AndroidAppHelper")
                                                .getMethod("currentApplication").invoke(null);
                                        if (app0 != null) {
                                            android.content.pm.PackageManager pm0 =
                                                    ((Context) app0).getPackageManager();
                                            try {
                                                pm0.getPackageInfo("com.android.packageinstaller", 0);
                                            } catch (Throwable e1) {
                                                inst = "未找到安装器";
                                            }
                                        }
                                    } catch (Throwable ignoredN) {
                                    }
                                    XposedHelpers.callMethod(pref0, "setSummary", inst);
                                    XposedHelpers.callMethod(pref0, "setEnabled", Boolean.TRUE);
                                    try {
                                        android.content.Intent pi = new android.content.Intent(
                                                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                                        pi.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                        XposedHelpers.callMethod(pref0, "setFragment", (Object) null);
                                        XposedHelpers.callMethod(pref0, "setIntent", pi);
                                        ClassLoader cl0 = pref0.getClass().getClassLoader();
                                        Class<?> li = Class.forName(
                                                "android.support.v7.preference.Preference$OnPreferenceClickListener",
                                                false, cl0);
                                        Object proxy = java.lang.reflect.Proxy.newProxyInstance(cl0,
                                                new Class<?>[]{li}, new java.lang.reflect.InvocationHandler() {
                                                    @Override
                                                    public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                                                        try {
                                                            Object app = Class.forName("android.app.AndroidAppHelper")
                                                                    .getMethod("currentApplication").invoke(null);
                                                            if (app != null) {
                                                                android.content.Intent i2 = new android.content.Intent(
                                                                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                                                                i2.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                                                                ((Context) app).startActivity(i2);
                                                                XposedBridge.log(TAG + ": installer row -> unknown sources (proxy)");
                                                            }
                                                        } catch (Throwable ignored) {
                                                        }
                                                        return "onPreferenceClick".equals(m.getName())
                                                                ? Boolean.TRUE : null;
                                                    }
                                                });
                                        XposedHelpers.callMethod(pref0, "setOnPreferenceClickListener", proxy);
                                    } catch (Throwable ignoredI) {
                                        XposedBridge.log(TAG + ": installer click proxy failed: " + ignoredI);
                                    }
                                    XposedBridge.log(TAG + ": assistant row -> package installer");
                                    param.setResult(null);
                                    return;
                                }
                            } catch (Throwable ignored0) {
                            }
                            Object r = XposedBridge.invokeOriginalMethod(
                                    param.method, param.thisObject, param.args);
                            param.setResult(r);
                        } catch (UnsupportedOperationException uoe) {
                            sSettingsInvokeBroken = true;
                        } catch (Throwable t) {
                            try {
                                Object pref = param.args[0];
                                XposedHelpers.callMethod(pref, "setSummary", "不可用（系统服务缺失）");
                                XposedHelpers.callMethod(pref, "setEnabled", false);
                                XposedBridge.log(TAG + ": default app row degraded: "
                                        + t.getMessage());
                            } catch (Throwable ignored) {
                            }
                            param.setResult(null);
                        }
                    }
                });
                XposedBridge.log(TAG + ": DefaultAppPreferenceController.updateState guarded");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook default app controller failed: " + t);
        }
    }

    /* ---------------- SystemUI 侧 ---------------- */

    private void hookSystemUI(XC_LoadPackage.LoadPackageParam lp) {
        hookKeyguardMediatorFixes(lp);
        hookKeyguardService(lp);
        // 兜底: StatusBarWindowManager.add hook 未命中时, 从 WindowManagerImpl.addView 注入
        try {
            XposedHelpers.findAndHookMethod("android.view.WindowManagerImpl", lp.classLoader,
                    "addView", View.class, ViewGroup.LayoutParams.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (sInjected) return;
                                Object a0 = param.args[0];
                                if (!(a0 instanceof View)) return;
                                View v = (View) a0;
                                if (v.getClass().getName().contains("StatusBarWindowView")) {
                                    injectStatusBarContent(v);
                                    XposedBridge.log(TAG + ": fallback inject from WindowManagerImpl.addView");
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": fallback addView hook installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fallback addView hook failed: " + t);
        }
        hookTileLayout(lp);
        // 0. 面板展开入口: 展开期间暂停"隐藏态强制 0 高度", 否则展开动画会被卡住
        try {
            Class<?> cq = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.CommandQueue", lp.classLoader);
            int n = 0;
            for (Method m : cq.getDeclaredMethods()) {
                if (!"animateExpandNotificationsPanel".equals(m.getName())
                        && !"animateExpandSettingsPanel".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        sForceSuspendUntil = android.os.SystemClock.uptimeMillis() + 3000;
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": CommandQueue expand hooked x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook CommandQueue failed: " + t);
        }

        
        // 1. 清除 policy_control
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.systemui.SystemUIApplication", lp.classLoader,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Context ctx = (Context) param.thisObject;
                                ContentResolver cr = ctx.getContentResolver();
                                String cur = Settings.Global.getString(cr, "policy_control");
                                if (cur != null && cur.length() > 0) {
                                    Settings.Global.putString(cr, "policy_control", null);
                                    XposedBridge.log(TAG + ": policy_control cleared (was: " + cur + ")");
                                }
                                installVolumePanel(ctx);
                                installTopStrip(ctx);
                                installBackGesture(ctx);
                                installGestureNav(ctx);
                                installTopSwipeReceiver(ctx);
                                installAospLock(ctx);
                                final Context kgCtx = ctx;
                                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                        new Runnable() {
                                            @Override
                                            public void run() {
                                                startKeyguardServiceIfNeeded(kgCtx);
                                            }
                                        }, 3000);
                                startPanelPoller(ctx);
                                hookNavigationBarView(lp);
                                injectKeyguardComponent(lp, ctx);
                                applyNavMode();
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": clear policy_control failed: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook SystemUIApplication failed: " + t);
        }

        // 2. 强制窗口高度 + 注入内容
        try {
            Class<?> swm = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.phone.StatusBarWindowManager", lp.classLoader);
            boolean hooked = false;
            for (final Method m : swm.getDeclaredMethods()) {
                if ("add".equals(m.getName())) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 2 && View.class.isAssignableFrom(pts[0]) && pts[1] == int.class) {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    param.args[1] = BAR_HEIGHT_PX;
                                } catch (Throwable ignored) {
                                }
                            }

                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    View v = (View) param.args[0];
                                    v.setVisibility(View.VISIBLE);
                                    injectStatusBarContent(v);
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + ": inject content failed: " + t);
                                }
                            }
                        });
                        hooked = true;
                        XposedBridge.log(TAG + ": StatusBarWindowManager.add hooked");
                    }
                } else if ("setBarHeight".equals(m.getName())) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 1 && pts[0] == int.class) {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    int v = (Integer) param.args[0];
                                    int max = screenHeight();
                                    // 窗口高度只做"不得超过屏幕"的保护(面板间隙由 applyGapCompression 处理)
                                    if (v < 0 || v > max) {
                                        param.args[0] = max;
                                        return;
                                    }
                                    PeekController c = sController;
                                    if (c == null || c.isPanelOpen()) return;
                                    // 隐藏状态下强制回到 desiredHeight(有手柄时为 0),
                                    // 否则 XTC 会自己把窗口设成 48px, 变成一条不可见的拦截带
                                    if (!c.isShown() && v <= BAR_HEIGHT_PX
                                            && android.os.SystemClock.uptimeMillis() >= sForceSuspendUntil) {
                                        if (v != c.desiredHeight()) {
                                            param.args[0] = c.desiredHeight();
                                        }
                                        return;
                                    }
                                    // 只在 XTC 把窗口彻底收起(v<=0)时补回最小高度
                                    if (v <= 0) {
                                        param.args[0] = c.desiredHeight();
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                        XposedBridge.log(TAG + ": StatusBarWindowManager.setBarHeight hooked");
                    }
                }
            }
            if (!hooked) {
                XposedBridge.log(TAG + ": StatusBarWindowManager.add(View,int) not found!");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook StatusBarWindowManager failed: " + t);
        }

        // 2.5 窗口布局兜底: 只对状态栏窗口做高度上限保护
        try {
            XposedHelpers.findAndHookMethod(
                    "android.view.WindowManagerImpl", lp.classLoader,
                    "updateViewLayout", View.class, ViewGroup.LayoutParams.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (sStatusBarRoot == null || param.args[0] != sStatusBarRoot) return;
                                Object a1 = param.args[1];
                                if (a1 instanceof WindowManager.LayoutParams) {
                                    WindowManager.LayoutParams wlp =
                                            (WindowManager.LayoutParams) a1;
                                    int max = screenHeight();
                                    PeekController c = sController;
                                    if (c != null && !c.isShown() && !c.isPanelOpen() && wlp.height <= BAR_HEIGHT_PX
                                            && android.os.SystemClock.uptimeMillis() >= sForceSuspendUntil) {
                                        // 隐藏状态: 窗口高度强制回 desiredHeight(有手柄时为 0)
                                        int dh = c.desiredHeight();
                                        if (wlp.height != dh) {
                                            wlp.height = dh;
                                        }
                                    } else if (wlp.height < 0 || wlp.height > max) {
                                        wlp.height = max;
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": WindowManagerImpl.updateViewLayout hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook WindowManagerImpl failed: " + t);
        }

        // 3. 面板开合同步: 只在展开/关闭状态跳变时处理
        try {
            Class<?> pb = XposedHelpers.findClass("com.android.systemui.statusbar.phone.PanelBar", lp.classLoader);
            int n = 0;
            for (Method m : pb.getDeclaredMethods()) {
                if (!"panelExpansionChanged".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    private boolean lastOpen = false;

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (sController == null) return;
                            float frac = (Float) param.args[0];
                            boolean expanded = (Boolean) param.args[1];
                            boolean open = expanded || frac > 0.02f;
                            if (open != lastOpen) {
                                lastOpen = open;
                                if (open) {
                                    sController.onPanelOpen();
                                } else {
                                    sController.onPanelClosed();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": PanelBar.panelExpansionChanged hooked x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook PanelBar failed: " + t);
        }

        // 6. 主题兜底: 该 ROM 的 SystemUI 主题里 colorAccent 是 ?attr/colorAccent
        //    自引用, 解析不出具体颜色, 任何用到 ?colorAccent 的布局(详情行、编辑面板
        //    磁贴行)在 inflate 时都会抛 "Failed to resolve attribute"。
        //    在两处兜底: Resources.getColorStateList(精确命中 colorAccent) 和
        //    TypedArray.getColorStateList(任何解析失败都退回一个默认颜色)。
        try {
            XposedHelpers.findAndHookMethod(
                    "android.content.res.Resources", lp.classLoader,
                    "getColorStateList", int.class, android.content.res.Resources.Theme.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object a0 = param.args[0];
                                if (a0 instanceof Integer && ((Integer) a0) == COLOR_ACCENT_ATTR) {
                                    param.setResult(ColorStateList.valueOf(ACCENT_FALLBACK));
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": Resources.getColorStateList(colorAccent) guarded");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook Resources.getColorStateList failed: " + t);
        }

        try {
            Class<?> ta = XposedHelpers.findClass("android.content.res.TypedArray", lp.classLoader);
            Method gcs = null;
            for (Method m : ta.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if ("getColorStateList".equals(m.getName()) && p.length == 1 && p[0] == int.class) {
                    gcs = m;
                    break;
                }
            }
            if (gcs != null) {
                XposedBridge.hookMethod(gcs, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sTypedArrayBroken) return;
                        try {
                            Object v = XposedBridge.invokeOriginalMethod(
                                    param.method, param.thisObject, param.args);
                            param.setResult(v);
                        } catch (UnsupportedOperationException uoe) {
                            sTypedArrayBroken = true;
                        } catch (Throwable t) {
                            param.setResult(ColorStateList.valueOf(ACCENT_FALLBACK));
                        }
                    }
                });
                XposedBridge.log(TAG + ": TypedArray.getColorStateList guarded");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook TypedArray.getColorStateList failed: " + t);
        }

        // 4. 崩溃兜底 A: 磁贴构造保护。
        //    ROM 的 stock 列表里有 LineageOS 的 livedisplay, 但对应资源数组
        //    (0x3f050007) 不存在, LiveDisplayTile 构造会抛 NotFound;
        //    而 TileQueryHelper.addStockTiles 没有 try/catch, 直接崩 SystemUI。
        try {
            Class<?> qf = XposedHelpers.findClass(
                    "com.android.systemui.qs.tileimpl.QSFactoryImpl", lp.classLoader);
            Method createTile = null;
            for (Method m : qf.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if ("createTile".equals(m.getName()) && p.length == 1 && p[0] == String.class) {
                    createTile = m;
                    break;
                }
            }
            if (createTile != null) {
                XposedBridge.hookMethod(createTile, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        String spec = (param.args[0] instanceof String)
                                ? (String) param.args[0] : null;
                        if (spec != null && spec.startsWith("livedisplay")) {
                            param.setResult(null);
                            return;
                        }
                        if (sInvokeOriginalBroken) return;
                        try {
                            Object tile = XposedBridge.invokeOriginalMethod(
                                    param.method, param.thisObject, param.args);
                            param.setResult(tile);
                        } catch (UnsupportedOperationException uoe) {
                            sInvokeOriginalBroken = true;
                            XposedBridge.log(TAG + ": invokeOriginalMethod unsupported, fallback");
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": tile '" + spec + "' skipped: " + t);
                            param.setResult(null);
                        }                    }
                });
                XposedBridge.log(TAG + ": QSFactoryImpl.createTile guarded");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook QSFactoryImpl failed: " + t);
        }

        // 5. 崩溃兜底 B: WiFi/蓝牙详情列表的行布局(qs_detail_item)在 inflate 时
        //    会因为主题里 ?android:attr/colorAccent 解析失败抛 InflateException。
        //    先走原始 inflate, 失败则用等价的自建行(Adapter 只认 icon/title/summary 三个 id)。
        try {
            Class<?> li = XposedHelpers.findClass("android.view.LayoutInflater", lp.classLoader);
            Method inflate3 = null;
            for (Method m : li.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if ("inflate".equals(m.getName()) && p.length == 3
                        && p[0] == int.class && ViewGroup.class.isAssignableFrom(p[1])
                        && p[2] == boolean.class) {
                    inflate3 = m;
                    break;
                }
            }
            if (inflate3 != null) {
                XposedBridge.hookMethod(inflate3, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (sQsDetailItemLayout == 0) return;
                            Object a0 = param.args[0];
                            if (!(a0 instanceof Integer) || ((Integer) a0) != sQsDetailItemLayout) {
                                return;
                            }
                            if (!sInvokeOriginalBroken) {
                                try {
                                    Object v = XposedBridge.invokeOriginalMethod(
                                            param.method, param.thisObject, param.args);
                                    param.setResult(v);
                                    return;
                                } catch (UnsupportedOperationException uoe) {
                                    sInvokeOriginalBroken = true;
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + ": qs_detail_item inflate failed, fallback");
                                }
                            }
                            param.setResult(buildDetailRow((ViewGroup) param.args[1]));
                        } catch (Throwable ignored) {
                        }
                    }
                });
                XposedBridge.log(TAG + ": LayoutInflater(qs_detail_item) guarded, layoutId="
                        + sQsDetailItemLayout);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook LayoutInflater failed: " + t);
        }
    }

    /** qs_detail_item 的等价兜底行: Adapter 只取 android.R.id.icon/title/summary */
    private static View buildDetailRow(ViewGroup parent) {
        try {
            Context ctx = parent != null ? parent.getContext() : null;
            if (ctx == null) return null;
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(24, 16, 24, 16);
            row.setMinimumHeight(96);

            ImageView icon = new ImageView(ctx);
            icon.setId(android.R.id.icon);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(48, 48);
            ilp.rightMargin = 16;
            row.addView(icon, ilp);

            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(ctx);
            title.setId(android.R.id.title);
            title.setTextColor(0xFFFFFFFF);
            title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 26f);
            TextView summary = new TextView(ctx);
            summary.setId(android.R.id.summary);
            summary.setTextColor(0xFF9E9E9E);
            summary.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 20f);
            texts.addView(title);
            texts.addView(summary);
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            // Adapter 还会找 android.R.id.icon2(断开按钮), 缺了会 NPE
            ImageView icon2 = new ImageView(ctx);
            icon2.setId(android.R.id.icon2);
            icon2.setVisibility(View.GONE);
            row.addView(icon2, new LinearLayout.LayoutParams(48, 48));
            return row;
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------------- 音量面板(自绘 overlay) ---------------- */

    /** ROM 没有可用的 VolumeUI, 这里自己在 SystemUI 里画一个音量面板 */
    private static void installVolumePanel(final Context ctx) {
        if (sVolumePanel != null) return;
        try {
            final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(28, 16, 28, 16);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xE6000000);
            bg.setCornerRadius(24f);
            box.setBackground(bg);

            TextView label = new TextView(ctx);
            label.setText("音量");
            label.setTextColor(0xFFFFFFFF);
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 20f);

            ProgressBar bar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(15);
            bar.setProgress(0);

            TextView pct = new TextView(ctx);
            pct.setTextColor(0xFF9E9E9E);
            pct.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 18f);

            box.addView(label);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    220, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = 8;
            blp.bottomMargin = 8;
            box.addView(bar, blp);
            box.addView(pct);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    2006, // TYPE_SYSTEM_OVERLAY
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.CENTER;
            wm.addView(box, lp);
            box.setVisibility(View.GONE);

            sVolumePanel = box;
            sVolumeBar = bar;
            sVolumePct = pct;
            sVolumeLabel = label;
            sVolumeHandler = new Handler(Looper.getMainLooper());
            sHideVolume = new Runnable() {
                @Override
                public void run() {
                    View p = sVolumePanel;
                    if (p != null) p.setVisibility(View.GONE);
                }
            };

            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    try {
                        int type = intent.getIntExtra(
                                "android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                        int value = intent.getIntExtra(
                                "android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                        if (type < 0 || value < 0) return;
                        showVolume(type, value);
                    } catch (Throwable ignored) {
                    }
                }
            };
            ctx.registerReceiver(receiver,
                    new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
            XposedBridge.log(TAG + ": volume panel installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install volume panel failed: " + t);
        }
    }

    private static void showVolume(int stream, int value) {
        ProgressBar bar = sVolumeBar;
        View panel = sVolumePanel;
        Handler h = sVolumeHandler;
        if (bar == null || panel == null || h == null) return;
        try {
            int max = 15;
            try {
                Context ctx = panel.getContext();
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) max = Math.max(1, am.getStreamMaxVolume(stream));
            } catch (Throwable ignored) {
            }
            bar.setMax(max);
            bar.setProgress(Math.min(value, max));
            TextView pct = sVolumePct;
            if (pct != null) {
                pct.setText(Math.round(value * 100f / Math.max(1, max)) + "%");
            }
            TextView label = sVolumeLabel;
            if (label != null) {
                label.setText(streamName(stream));
            }
            panel.setVisibility(View.VISIBLE);
            h.removeCallbacks(sHideVolume);
            h.postDelayed(sHideVolume, 1600);
        } catch (Throwable ignored) {
        }
    }

    private static String streamName(int stream) {
        switch (stream) {
            case AudioManager.STREAM_MUSIC:
                return "媒体音量";
            case AudioManager.STREAM_RING:
                return "铃声音量";
            case AudioManager.STREAM_NOTIFICATION:
                return "通知音量";
            case AudioManager.STREAM_ALARM:
                return "闹钟音量";
            case AudioManager.STREAM_VOICE_CALL:
                return "通话音量";
            case AudioManager.STREAM_SYSTEM:
                return "系统音量";
            default:
                return "音量";
        }
    }

    /* ---------------- 顶部中间下拉手柄 ---------------- */

    /**
     * 方案 A: 状态栏窗口常态 0 高度(不拦顶部整条边),
     * 另建一个 88x26 的小 overlay(中间一条半透明圆角短线)只接收这块的触摸。
     */
    private static void installHandle(final Context ctx) {
        if (sHandleView != null) return;
        try {
            final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            LinearLayout wrap = new LinearLayout(ctx);
            wrap.setGravity(Gravity.CENTER);

            View line = new View(ctx);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(0x99FFFFFF);
            bg.setCornerRadius(3f);
            line.setBackground(bg);
            wrap.addView(line, new LinearLayout.LayoutParams(56, 6));

            wrap.setOnTouchListener(new View.OnTouchListener() {
                private float downY;
                private boolean moved;
                private boolean expanded;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    PeekController c = sController;
                    if (c == null) return false;
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downY = e.getRawY();
                            moved = false;
                            expanded = false;
                            c.onUserTouchStart();
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            float dy = e.getRawY() - downY;
                            if (dy > 6 && !moved) {
                                moved = true;
                                c.show(true); // 唤出状态栏(4s 后自动隐藏)
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                            float upDy = e.getRawY() - downY;
                            if (!moved) {
                                c.show(true); // 单击手柄: 短暂显示
                            } else {
                                // 分两次拉: 拉手只负责唤出状态栏, 展开交给第二次手势
                                c.onUserTouchEnd();
                            }
                            return true;
                        case MotionEvent.ACTION_CANCEL:
                            c.onUserTouchEnd();
                            return true;
                    }
                    return false;
                }
            });

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    88, 26,
                    2003, // TYPE_SYSTEM_ALERT (可触摸)
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = 4;
            wm.addView(wrap, lp);
            sHandleView = wrap;
            sHandleOk = true;
            if (sLauncherNative && sLauncherForeground) {
                wrap.setVisibility(View.GONE);
            }
            XposedBridge.log(TAG + ": handle installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install handle failed: " + t);
            sHandleOk = false;
        }
    }

    /* ---------------- Chrome 适配 ---------------- */

    /**
     * Chrome 134 在这块表上:
     *  1) 系统密度 320dpi, Chrome 的 UI 按 2x 渲染, 320px 宽的屏幕上巨大;
     *  2) 该 ROM 没有 shortcut 系统服务, ShortcutManager 为 null,
     *     Chrome 启动后空闲任务调用 addDynamicShortcuts 直接 NPE。
     * 这里把 Chrome 的 Configuration 密度改成 160dpi(1x), 并吞掉那个空闲任务异常。
     */
    private void hookChrome(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> idle = XposedHelpers.findClass("io0", lp.classLoader);
            int n = 0;
            for (Method m : idle.getDeclaredMethods()) {
                if (!"run".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object r = XposedBridge.invokeOriginalMethod(
                                    param.method, param.thisObject, param.args);
                            param.setResult(r);
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": chrome shortcut task swallowed: " + t);
                            param.setResult(null);
                        }
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": chrome shortcut idle guarded x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": chrome shortcut hook failed: " + t);
        }
    }

    /* ---------------- 顶部触摸触发条(可靠触发) ---------------- */

    private static volatile View sTopStrip;

    private static void installTopStrip(final Context ctx) {
        if (sTopStrip != null) return;
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            View strip = new View(ctx);
            strip.setBackgroundColor(0x01000000);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    screenWidth(), Math.max(4, Math.min(16, sTriggerHeight)), 2003,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.x = 0;
            lp.y = 0;
            strip.setOnTouchListener(new View.OnTouchListener() {
                private float downY;
                private boolean shownOnce;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    PeekController pc = sController;
                    if (pc == null) return false;
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downY = e.getRawY();
                            shownOnce = false;
                            pc.onUserTouchStart();
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            float dy = e.getRawY() - downY;
                            if (!shownOnce && dy > 6) {
                                shownOnce = true;
                                pc.show(false);
                                refreshTopStrip();
                            }
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                            pc.onUserTouchEnd();
                            refreshTopStrip();
                            return true;
                        case MotionEvent.ACTION_CANCEL:
                            pc.onUserTouchEnd();
                            refreshTopStrip();
                            return true;
                    }
                    return false;
                }
            });
            wm.addView(strip, lp);
            sTopStrip = strip;
            refreshTopStrip();
            XposedBridge.log(TAG + ": top strip installed h=" + sTriggerHeight);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install top strip failed: " + t);
        }
    }

    private static void refreshTopStrip() {
        View v = sTopStrip;
        if (v == null) return;
        try {
            boolean hide = sController != null && (sController.isShown() || sController.isDesktopHidden());
            v.setVisibility(hide ? View.GONE : View.VISIBLE);
        } catch (Throwable ignored) {
        }
    }
    /* ---------------- 独立 overlay 状态栏(不依赖系统 StatusBar 窗口) ---------------- */

    private static volatile android.widget.LinearLayout sOverlayBar;
    private static volatile TextView sOverlayClock;
    private static volatile TextView sOverlayBatt;
    private static volatile Handler sOverlayHandler;
    private static volatile Runnable sOverlayHide;

    private static void installOverlayBar(final Context ctx) {
        if (sOverlayBar != null) return;
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            android.widget.LinearLayout row = new android.widget.LinearLayout(ctx);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(16, 0, 16, 0);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xCC000000);
            row.setBackground(bg);

            TextView clock = new TextView(ctx);
            clock.setTextColor(0xFFFFFFFF);
            clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 24f);
            row.addView(clock, new android.widget.LinearLayout.LayoutParams(
                    0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView batt = new TextView(ctx);
            batt.setTextColor(0xFFFFFFFF);
            batt.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 22f);
            row.addView(batt, new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    screenWidth(), BAR_HEIGHT_PX, 2003,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.x = 0;
            lp.y = 0;
            row.setOnTouchListener(new View.OnTouchListener() {
                private float downY;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downY = e.getRawY();
                            XposedBridge.log(TAG + ": overlay down y=" + downY);
                            if (sOverlayHandler != null) sOverlayHandler.removeCallbacks(sOverlayHide);
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            float dy = e.getRawY() - downY;
                            if (dy > 30) {
                                XposedBridge.log(TAG + ": overlay drag -> panel dy=" + dy);
                                hideOverlayBar();
                                expandPanel(ctx);
                                return true;
                            }
                            if (dy < -30) {
                                hideOverlayBar();
                                return true;
                            }
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                            if (sOverlayHandler != null) {
                                sOverlayHandler.removeCallbacks(sOverlayHide);
                                sOverlayHandler.postDelayed(sOverlayHide, AUTO_HIDE_MS);
                            }
                            return true;
                    }
                    return false;
                }
            });
            wm.addView(row, lp);
            row.setVisibility(View.GONE);
            sOverlayBar = row;
            sOverlayClock = clock;
            sOverlayBatt = batt;
            sOverlayHandler = new Handler(Looper.getMainLooper());
            sOverlayHide = new Runnable() {
                @Override
                public void run() {
                    hideOverlayBar();
                }
            };
            XposedBridge.log(TAG + ": overlay bar installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install overlay bar failed: " + t);
        }
    }

    private static void updateOverlayBar() {
        try {
            TextView c = sOverlayClock;
            if (c != null) {
                c.setText(new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                        .format(new java.util.Date()));
            }
            TextView b = sOverlayBatt;
            if (b != null) {
                Context ctx = sOverlayBar.getContext();
                Object bm = ctx.getSystemService(Context.BATTERY_SERVICE);
                int pct = (Integer) XposedHelpers.callMethod(bm, "getIntProperty", 4);
                b.setText("\u26A1 " + pct + "%");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void showOverlayBar() {
        android.widget.LinearLayout bar = sOverlayBar;
        Handler h = sOverlayHandler;
        if (bar == null || h == null) return;
        try {
            updateOverlayBar();
            bar.setVisibility(View.VISIBLE);
            h.removeCallbacks(sOverlayHide);
            h.postDelayed(sOverlayHide, AUTO_HIDE_MS);
            // 简单走秒
            h.post(new Runnable() {
                @Override
                public void run() {
                    if (sOverlayBar != null && sOverlayBar.getVisibility() == View.VISIBLE) {
                        updateOverlayBar();
                        if (sOverlayHandler != null) sOverlayHandler.postDelayed(this, 15000);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void hideOverlayBar() {
        android.widget.LinearLayout bar = sOverlayBar;
        if (bar == null) return;
        try {
            bar.setVisibility(View.GONE);
        } catch (Throwable ignored) {
        }
    }
    /* ---------------- 手势导航(底部) ---------------- */

    private static volatile View sNavStrip;
    private static volatile android.widget.FrameLayout sNavHint;
    private static volatile WindowManager.LayoutParams sNavHintLp;
    private static volatile WindowManager sNavWm;
    private static volatile boolean sNavInstalled;
    private static volatile int sNavHeightPx = 20;
    private static volatile int sHintPercent = 60;
    private static volatile boolean sHintShow = true;
    private static volatile boolean sHideOtherPages = false;
    private static volatile boolean sGestureNavOn = true;
    private static volatile boolean sNavMode3Key;
    private static volatile int sNavModeCache = -1;
    private static volatile long sNavModeAt;
    private static volatile int sGestureNavCache = -1;
    private static volatile long sGestureNavAt;
    private static volatile Object sWms;
    private static volatile boolean sInsetProbed;
    private static volatile int sInsetLogCount;
    private static volatile Object sBarCtrl;
    private static volatile Context sSystemCtx;
    private static volatile int sBackFixCache = -1;
    private static volatile long sBackFixAt;
    private static volatile int sBarShownCache = -1;
    private static volatile long sBarShownAt;

    /** SystemUI 侧写状态栏显示状态, 供 system_server 的稳定 insets 使用 */
    private static void writeBarShown(Context ctx, boolean shown) {
        if (ctx == null) return;
        int v = shown ? 1 : 0;
        if (sBarShownWritten == v) return;
        try {
            Settings.Global.putInt(ctx.getContentResolver(), KEY_BAR_SHOWN, v);
            sBarShownWritten = v;
        } catch (Throwable ignored) {
        }
    }

    private static boolean navMode3Key(Context c) {
        long now = System.currentTimeMillis();
        if (sNavModeCache < 0 || now - sNavModeAt > 2000) {
            try {
                sNavModeCache = Settings.Global.getInt(c.getContentResolver(), KEY_NAV_MODE, 0);
            } catch (Throwable t) {
                sNavModeCache = 0;
            }
            sNavModeAt = now;
        }
        return sNavModeCache == 1;
    }

    private static volatile int sLastNavMode = -1;

    private static void applyNavMode() {
        Context ctx = sSysuiCtx;
        if (ctx == null) return;
        int mode = sNavMode3Key ? 1 : 0;
        if (sLastNavMode != -1 && sLastNavMode != mode) {
            // 导航模式切换需要重建导航栏窗口, 重启 SystemUI 最省事
            XposedBridge.log(TAG + ": nav mode changed -> restart systemui");
            android.os.Process.killProcess(android.os.Process.myPid());
            return;
        }
        sLastNavMode = mode;
        if (sNavMode3Key) {
            removeGestureNav();
            removeBackGesture();
        } else {
            if (sBackEnabled) installBackGesture(ctx);
            if (sGestureNavOn) installGestureNav(ctx);
        }
        XposedBridge.log(TAG + ": nav mode 3key=" + sNavMode3Key);
    }

    private static boolean gestureNavEnabled(Context c) {
        long now = System.currentTimeMillis();
        if (sGestureNavCache < 0 || now - sGestureNavAt > 2000) {
            try {
                sGestureNavCache = Settings.Global.getInt(
                        c.getContentResolver(), KEY_GESTURE_NAV, 1);
            } catch (Throwable t) {
                sGestureNavCache = 1;
            }
            sGestureNavAt = now;
        }
        return sGestureNavCache == 1;
    }

    private static boolean barShown(Context c) {
        if (c == null) return false;
        long now = System.currentTimeMillis();
        if (sBarShownCache < 0 || now - sBarShownAt > 800) {
            try {
                sBarShownCache = Settings.Global.getInt(
                        c.getContentResolver(), KEY_BAR_SHOWN, 0);
            } catch (Throwable t) {
                sBarShownCache = 0;
            }
            sBarShownAt = now;
        }
        return sBarShownCache == 1;
    }

    private static void goHome(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_HOME)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            XposedBridge.log(TAG + ": gesture home");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": gesture home failed: " + t);
        }
    }

    private static void goRecents(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent()
                    .setClassName("com.android.systemui",
                            "com.android.systemui.recents.RecentsActivity")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            XposedBridge.log(TAG + ": gesture recents");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": gesture recents failed: " + t);
        }
    }

    private static void updateGestureNavHint(float dy) {
        android.widget.FrameLayout hint = sNavHint;
        WindowManager wm = sNavWm;
        WindowManager.LayoutParams lp = sNavHintLp;
        if (hint == null || wm == null || lp == null) return;
        try {
            float t = Math.min(1f, dy / 80f);
            lp.y = (int) (-Math.min(28f, dy * 0.35f));
            hint.setAlpha(0.35f + 0.65f * t);
            if (hint.getVisibility() != View.VISIBLE) hint.setVisibility(View.VISIBLE);
            wm.updateViewLayout(hint, lp);
        } catch (Throwable ignored) {
        }
    }

    private static void hideGestureNavHint() {
        android.widget.FrameLayout hint = sNavHint;
        if (hint == null) return;
        try {
            hint.setVisibility(View.GONE);
        } catch (Throwable ignored) {
        }
    }

    private static void removeGestureNav() {
        try {
            if (sNavStrip != null && sNavWm != null) sNavWm.removeView(sNavStrip);
        } catch (Throwable ignored) {
        }
        try {
            if (sNavHint != null && sNavWm != null) sNavWm.removeView(sNavHint);
        } catch (Throwable ignored) {
        }
        sNavStrip = null;
        sNavHint = null;
        sNavInstalled = false;
    }

    private static void applyGestureNav(Context ctx) {
        removeGestureNav();
        if (sGestureNavOn && ctx != null) installGestureNav(ctx);
    }

    private static void installGestureNav(final Context ctx) {
        if (sNavInstalled) return;
        try {
            final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            sNavWm = wm;

            // 提示线(平时隐藏, 仅显示)
            android.widget.FrameLayout hint = new android.widget.FrameLayout(ctx);
            android.view.View pill = new android.view.View(ctx);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xCCFFFFFF);
            bg.setCornerRadius(3f);
            pill.setBackground(bg);
            hint.addView(pill, new android.widget.FrameLayout.LayoutParams(48, 6,
                    android.view.Gravity.CENTER));
            WindowManager.LayoutParams hlp = new WindowManager.LayoutParams(
                    80, 24, 2003,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            hlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            hlp.y = 0;
            wm.addView(hint, hlp);
            hint.setVisibility(View.GONE);
            sNavHint = hint;
            sNavHintLp = hlp;

            // 底部触摸条
            View strip = new View(ctx);
            strip.setBackgroundColor(0x01000000);
            WindowManager.LayoutParams slp = new WindowManager.LayoutParams(
                    screenWidth(), sNavHeightPx, 2003,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            slp.gravity = Gravity.BOTTOM | Gravity.LEFT;
            slp.x = 0;
            slp.y = 0;
            strip.setOnTouchListener(new View.OnTouchListener() {
                private float downY;
                private long downAt;
                private boolean moved;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downY = e.getRawY();
                            downAt = android.os.SystemClock.uptimeMillis();
                            moved = false;
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            float dy = downY - e.getRawY();
                            if (dy > 6 && !moved) moved = true;
                            if (moved) updateGestureNavHint(dy);
                            return true;
                        }
                        case MotionEvent.ACTION_UP: {
                            float dy = downY - e.getRawY();
                            long dur = android.os.SystemClock.uptimeMillis() - downAt;
                            hideGestureNavHint();
                            if (dy >= 60) {
                                if (dur >= 350) goRecents(ctx);
                                else goHome(ctx);
                            }
                            return true;
                        }
                        case MotionEvent.ACTION_CANCEL:
                            hideGestureNavHint();
                            return true;
                    }
                    return false;
                }
            });
            wm.addView(strip, slp);
            sNavStrip = strip;
            sNavInstalled = true;
            XposedBridge.log(TAG + ": gesture nav installed height=" + sNavHeightPx);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install gesture nav failed: " + t);
        }
    }
    /* ---------------- 顶部下滑(系统手势)唤起状态栏 ---------------- */

    private static boolean isLauncherTop(Context ctx) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<android.app.ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks != null && !tasks.isEmpty() && tasks.get(0).topActivity != null) {
                return "com.xtc.i3launcher".equals(tasks.get(0).topActivity.getPackageName());
            }
        } catch (Throwable ignored) {
        }
        return sLauncherForeground;
    }

    /** SystemUI 侧轮询前台包名, 修正 launcher 前后台标志(launcher 侧写入不可靠) */
    private static void startForegroundWatcher(final Context ctx) {
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean launcherTop = isLauncherTop(ctx);
                    if (launcherTop != sLauncherForeground) {
                        sLauncherForeground = launcherTop;
                        PeekController c = sController;
                        if (c != null) c.setDesktopHidden(sLauncherNative && launcherTop);
                        updateBackStripVisibility();
                        XposedBridge.log(TAG + ": fg top -> launcher=" + launcherTop);
                    }
                } catch (Throwable ignored) {
                }
                h.postDelayed(this, 2000);
            }
        }, 2000);
    }

    private static void installTopSwipeReceiver(Context ctx) {
        try {
            ctx.registerReceiver(new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context c, android.content.Intent intent) {
                    PeekController pc = sController;
                    if (pc == null) return;
                    if (pc.isShown()) {
                        // 状态栏已经显示: 这次下拉交给状态栏自己的手势(展开控制中心)
                        return;
                    }
                    // 同一次下滑手势的剩余事件不要触发面板展开
                    sSuppressBarGestureUntil = android.os.SystemClock.uptimeMillis() + 700;
                    pc.show(true);
                }
            }, new android.content.IntentFilter(ACTION_TOP_SWIPE));
            XposedBridge.log(TAG + ": top swipe receiver registered");
            startForegroundWatcher(ctx);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": top swipe receiver failed: " + t);
        }
    }

    /* ---------------- 左侧返回手势 ---------------- */

    private static void applyBackGesture() {
        Context ctx = sSysuiCtx;
        if (ctx == null) return;
        removeBackGesture();
        if (sBackEnabled) installBackGesture(ctx);
    }

    private static void removeBackGesture() {
        try {
            if (sBackStrip != null && sBackWm != null) sBackWm.removeView(sBackStrip);
        } catch (Throwable ignored) {
        }
        try {
            if (sBackArrow != null && sBackWm != null) sBackWm.removeView(sBackArrow);
        } catch (Throwable ignored) {
        }
        sBackStrip = null;
        sBackArrow = null;
        sBackInstalled = false;
    }

    private static void installBackGesture(final Context ctx) {
        sSysuiCtx = ctx;
        try {
            sBackEnabled = Settings.Global.getInt(ctx.getContentResolver(), KEY_BACK_GESTURE, 1) == 1;
            int bw = Settings.Global.getInt(ctx.getContentResolver(), KEY_BACK_WIDTH, DEFAULT_BACK_WIDTH);
            sBackWidthPx = Math.max(BACK_EDGE_MIN, Math.min(BACK_EDGE_MAX, bw));
        } catch (Throwable ignored) {
        }
        if (!sBackEnabled || sBackInstalled) return;
        try {
            final WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            sBackWm = wm;
            final int h = screenHeight();

            // 箭头层: 只显示, 不接收触摸
            android.widget.FrameLayout arrow = new android.widget.FrameLayout(ctx);
            arrow.addView(new BackArrowView(ctx), new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            WindowManager.LayoutParams alp = new WindowManager.LayoutParams(
                    96, 96, 2003,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            alp.gravity = Gravity.LEFT | Gravity.TOP;
            alp.x = 0;
            alp.y = h / 2 - 48;
            wm.addView(arrow, alp);
            arrow.setVisibility(View.GONE);
            sBackArrow = arrow;
            sBackArrowLp = alp;

            // 左边缘触摸条
            View strip = new View(ctx);
            strip.setBackgroundColor(0x01000000);
            WindowManager.LayoutParams slp = new WindowManager.LayoutParams(
                    sBackWidthPx, h, 2003,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            slp.gravity = Gravity.LEFT | Gravity.TOP;
            slp.x = 0;
            slp.y = 0;
            strip.setOnTouchListener(new View.OnTouchListener() {
                private float downX;
                private boolean dragging;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = e.getRawX();
                            dragging = false;
                            return true;
                        case MotionEvent.ACTION_MOVE: {
                            float dx = e.getRawX() - downX;
                            if (dx > 4) dragging = true;
                            if (dragging) updateBackArrow(dx, e.getRawY());
                            return true;
                        }
                        case MotionEvent.ACTION_UP: {
                            float dx = e.getRawX() - downX;
                            boolean fire = dragging && dx >= BACK_TRIGGER_PX;
                            hideBackArrow();
                            dragging = false;
                            if (fire) injectBack(v.getContext());
                            return true;
                        }
                        case MotionEvent.ACTION_CANCEL:
                            hideBackArrow();
                            dragging = false;
                            return true;
                    }
                    return false;
                }
            });
            wm.addView(strip, slp);
            sBackStrip = strip;
            sBackInstalled = true;
            updateBackStripVisibility();
            XposedBridge.log(TAG + ": back gesture installed width=" + sBackWidthPx);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install back gesture failed: " + t);
        }
    }

    /** 桌面(launcher 前台)时不启用返回手势 */
    private static void updateBackStripVisibility() {
        View s = sBackStrip;
        if (s == null) return;
        try {
            s.setVisibility(sLauncherForeground ? View.GONE : View.VISIBLE);
        } catch (Throwable ignored) {
        }
    }

    private static void updateBackArrow(float dx, float rawY) {
        WindowManager.LayoutParams lp = sBackArrowLp;
        android.widget.FrameLayout arrow = sBackArrow;
        WindowManager wm = sBackWm;
        if (lp == null || arrow == null || wm == null) return;
        try {
            float t = Math.min(1f, dx / BACK_TRIGGER_PX);
            lp.x = (int) Math.min(56f, dx * 0.6f);
            lp.y = (int) Math.max(0, Math.min(screenHeight() - 96, rawY - 48));
            arrow.setAlpha(0.25f + 0.75f * t);
            arrow.setScaleX(0.6f + 0.4f * t);
            arrow.setScaleY(0.6f + 0.4f * t);
            if (arrow.getVisibility() != View.VISIBLE) arrow.setVisibility(View.VISIBLE);
            wm.updateViewLayout(arrow, lp);
            arrow.invalidate();
        } catch (Throwable ignored) {
        }
    }

    private static void hideBackArrow() {
        android.widget.FrameLayout arrow = sBackArrow;
        if (arrow == null) return;
        try {
            arrow.setVisibility(View.GONE);
        } catch (Throwable ignored) {
        }
    }

    private static void injectBack(Context ctx) {
        boolean fix = true;
        try {
            fix = Settings.Global.getInt(ctx.getContentResolver(), KEY_BACK_FIX, 1) == 1;
        } catch (Throwable ignored) {
        }
        if (fix) {
            try {
                long now = android.os.SystemClock.uptimeMillis();
                Object im = ctx.getSystemService(Context.INPUT_SERVICE);
                android.view.KeyEvent down = new android.view.KeyEvent(now, now,
                        android.view.KeyEvent.ACTION_DOWN,
                        android.view.KeyEvent.KEYCODE_BACK, 0);
                android.view.KeyEvent up = new android.view.KeyEvent(now, now,
                        android.view.KeyEvent.ACTION_UP,
                        android.view.KeyEvent.KEYCODE_BACK, 0);
                down.setSource(android.view.InputDevice.SOURCE_KEYBOARD);
                up.setSource(android.view.InputDevice.SOURCE_KEYBOARD);
                XposedHelpers.callMethod(im, "injectInputEvent", down, 0);
                XposedHelpers.callMethod(im, "injectInputEvent", up, 0);
                XposedBridge.log(TAG + ": back key injected");
                return;
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": back key inject failed, fallback broadcast: " + t);
            }
        }
        try {
            String pkg = null;
            try {
                android.app.ActivityManager am = (android.app.ActivityManager)
                        ctx.getSystemService(Context.ACTIVITY_SERVICE);
                java.util.List<android.app.ActivityManager.RunningTaskInfo> tasks =
                        am.getRunningTasks(1);
                if (tasks != null && !tasks.isEmpty()) {
                    pkg = tasks.get(0).topActivity.getPackageName();
                }
            } catch (Throwable ignored) {
            }
            android.content.Intent i = new android.content.Intent(ACTION_BACK)
                    .addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
            if (pkg != null) i.setPackage(pkg);
            ctx.sendBroadcast(i);
            XposedBridge.log(TAG + ": back broadcast sent -> " + pkg);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": back broadcast failed: " + t);
        }
    }

    /** 所有进程: 记录前台 Activity 并注册 BACK 广播接收器 */
    private void hookAllAppsBack(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> activity = XposedHelpers.findClass("android.app.Activity", lp.classLoader);
            Method onResume = activity.getDeclaredMethod("onResume");
            XposedBridge.hookMethod(onResume, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        final android.app.Activity a = (android.app.Activity) param.thisObject;
                        sTopActivity = new java.lang.ref.WeakReference<Object>(a);
                        ensureBackReceiver(a);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void ensureBackReceiver(final android.app.Activity a) {
        if (sBackReceiverRegistered) return;
        sBackReceiverRegistered = true;
        try {
            a.getApplicationContext().registerReceiver(new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context c, android.content.Intent intent) {
                    final Object o = sTopActivity != null ? sTopActivity.get() : null;
                    if (!(o instanceof android.app.Activity)) return;
                    final android.app.Activity act = (android.app.Activity) o;
                    act.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (!act.isFinishing()) act.onBackPressed();
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
            }, new android.content.IntentFilter(ACTION_BACK));
            XposedBridge.log(TAG + ": back receiver registered");
        } catch (Throwable ignored) {
        }
    }

    /** Android 10 风格返回箭头: 半透明圆底 + chevron */
    static class BackArrowView extends View {
        BackArrowView(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            android.graphics.Paint bg = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            bg.setColor(0x66000000);
            canvas.drawCircle(cx, cy, Math.min(w, h) * 0.34f, bg);
            android.graphics.Paint p = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xFFFFFFFF);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(6f);
            p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(cx + 10, cy - 16);
            path.lineTo(cx - 10, cy);
            path.lineTo(cx + 10, cy + 16);
            canvas.drawPath(path, p);
        }
    }

    /** 所有进程: 返回手势开启时, 屏蔽原来的 SwipeDismissLayout 滑动关闭 */
    /** 应用自绘的状态栏底色改成透明(否则 visible inset 30px 会显示成黑条) */
    /** 手势导航模式下强制隐藏三键导航栏视图(包括最近任务界面) */
    private void hookNavigationBarView(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> nbv = XposedHelpers.findClass(
                    "com.android.systemui.statusbar.phone.NavigationBarView", lp.classLoader);
            for (final Method m : nbv.getDeclaredMethods()) {
                if (!"setVisibility".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            View v = (View) param.thisObject;
                            Context c = v.getContext();
                            if (c != null && gestureNavEnabled(c) && !navMode3Key(c)) {
                                param.args[0] = View.GONE;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
            XposedBridge.log(TAG + ": NavigationBarView.setVisibility hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook NavigationBarView failed: " + t);
        }
    }

    private void hookStatusBarColor(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> w = XposedHelpers.findClass("android.view.Window", lp.classLoader);
            java.lang.reflect.Method m = w.getDeclaredMethod("setStatusBarColor", int.class);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.args[0] = 0x00000000;
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void hookSwipeDismiss(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> sdl = XposedHelpers.findClass(
                    "com.android.internal.widget.SwipeDismissLayout", lp.classLoader);
            int n = 0;
            for (Method m : sdl.getDeclaredMethods()) {
                if (!"onInterceptTouchEvent".equals(m.getName())
                        && !"onTouchEvent".equals(m.getName())) continue;
                if (m.getParameterTypes().length != 1
                        || m.getParameterTypes()[0] != MotionEvent.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            View v = (View) param.thisObject;
                            if (backGestureOn(v.getContext())) {
                                param.setResult(Boolean.FALSE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            if (n > 0) XposedBridge.log(TAG + ": SwipeDismissLayout hooked x" + n);
        } catch (Throwable ignored) {
        }
    }

    private static boolean backGestureOn(Context c) {
        if (navMode3Key(c)) return false;
        long now = System.currentTimeMillis();
        if (sBackOnCache < 0 || now - sBackOnAt > 3000) {
            try {
                sBackOnCache = Settings.Global.getInt(
                        c.getContentResolver(), KEY_BACK_GESTURE, 1);
            } catch (Throwable t) {
                sBackOnCache = 1;
            }
            sBackOnAt = now;
        }
        return sBackOnCache == 1;
    }

    /* ---------------- 注入状态栏内容 ---------------- */

    private void injectStatusBarContent(View statusBarWindowView) {
        if (!(statusBarWindowView instanceof ViewGroup)) return;
        final ViewGroup vg = (ViewGroup) statusBarWindowView;
        if (sInjected) return;
        sInjected = true;
        sStatusBarRoot = vg;
        try {
            int panelId = vg.getContext().getResources()
                    .getIdentifier("notification_panel", "id", "com.android.systemui");
            if (panelId != 0) sNotificationPanel = vg.findViewById(panelId);
            final ViewGroup sbRoot = vg;
            sbRoot.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override
                        public void onGlobalLayout() {
                            try {
                                if (sNotificationPanel == null) {
                                    int pid2 = sbRoot.getContext().getResources()
                                            .getIdentifier("notification_panel", "id", "com.android.systemui");
                                    if (pid2 != 0) sNotificationPanel = sbRoot.findViewById(pid2);
                                }
                                View p = sNotificationPanel;
                                if (p == null || p.getVisibility() != View.VISIBLE) return;
                                if (p.getHeight() < 200) return;
                                long now = android.os.SystemClock.uptimeMillis();
                                if (now - sLastCcApply < 600) return;
                                sLastCcApply = now;
                        // applyControlCenterTiles(); // 暂缓: 第一版重叠, 待改 TileLayout 方案
                                // applyNotificationTweaks(); // 已撤回: 通知行调整会与原生布局冲突
                            applyPanelOffset();
                            if (sStatusBarRoot != null) startKeyguardServiceIfNeeded(sStatusBarRoot.getContext());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log(TAG + ": inject panel=" + (sNotificationPanel != null) + " id=" + panelId);
            if (sNotificationPanel != null) {
                sNotificationPanel.getViewTreeObserver().addOnGlobalLayoutListener(
                        new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                            @Override
                            public void onGlobalLayout() {
                                try {
                                    View p = sNotificationPanel;
                                    if (p == null || p.getVisibility() != View.VISIBLE) return;
                                    if (p.getHeight() < 200) return;
                                    long now = android.os.SystemClock.uptimeMillis();
                                    if (now - sLastCcApply < 600) return;
                                    sLastCcApply = now;
                        // applyControlCenterTiles(); // 暂缓: 第一版重叠, 待改 TileLayout 方案
                                    // applyNotificationTweaks(); // 已撤回: 通知行调整会与原生布局冲突
                            applyPanelOffset();
                            if (sStatusBarRoot != null) startKeyguardServiceIfNeeded(sStatusBarRoot.getContext());
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            }
            sQsDetailItemLayout = vg.getContext().getResources()
                    .getIdentifier("qs_detail_item", "layout", "com.android.systemui");
        } catch (Throwable ignored) {
        }
        final Context ctx = vg.getContext();
        if (vg.findViewWithTag(TAG) != null) return;

        final LinearLayout bar = new LinearLayout(ctx);
        bar.setTag(TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xB01A1A1A);
        bar.setPadding(20, 0, 20, 0);

        final TextView clock = new TextView(ctx);
        clock.setTextColor(Color.WHITE);
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CLOCK_TEXT_PX);
        clock.setGravity(Gravity.CENTER_VERTICAL);
        clock.setIncludeFontPadding(false);

        final TextView battery = new TextView(ctx);
        battery.setTextColor(Color.WHITE);
        battery.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, BATT_TEXT_PX);
        battery.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        battery.setIncludeFontPadding(false);

        bar.addView(clock, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        bar.addView(battery, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                clock.setText(DateFormat.format("HH:mm", new Date()));
                handler.postDelayed(this, 15000);
            }
        };
        tick.run();

        try {
            BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                    int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    if (level >= 0) {
                        int pct = Math.round(level * 100f / scale);
                        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                                || status == BatteryManager.BATTERY_STATUS_FULL;
                        battery.setText((charging ? "\u26A1" : "") + pct + "%");
                    }
                }
            };
            Intent sticky = ctx.registerReceiver(batteryReceiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) batteryReceiver.onReceive(ctx, sticky);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": battery receiver failed: " + t);
        }

        vg.addView(bar, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 唤出控制器
        final PeekController controller = new PeekController(vg, bar, handler);
        sController = controller;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    PeekController c = sController;
                    if (c != null) c.reconcile();
                } catch (Throwable ignored) {
                }
                handler.postDelayed(this, 500);
            }
        }, 800);
        if (sLauncherNative && sLauncherForeground) {
            controller.setDesktopHidden(true);
        }

        vg.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            private boolean expandedOnce;
            private boolean collapsedOnce;
            private boolean shownAtDown;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (android.os.SystemClock.uptimeMillis() < sSuppressBarGestureUntil) return true;
                XposedBridge.log(TAG + ": sbtouch action=" + e.getActionMasked() + " y=" + e.getRawY());
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    controller.normalizePanelState();
                }
                if (controller.isPanelOpen()) {
                    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        downY = e.getRawY();
                        return e.getRawY() < 120;
                    }
                    if (e.getActionMasked() == MotionEvent.ACTION_MOVE
                            && e.getRawY() - downY < -40) {
                        collapsePanel(ctx);
                        return true;
                    }
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        return true;
                    }
                    return false;
                }
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = e.getRawY();
                        expandedOnce = false;
                        collapsedOnce = false;
                        shownAtDown = controller.isShown();
                        controller.onUserTouchStart();
                        return controller.isPeekEnabled() || controller.isShown();
                    case MotionEvent.ACTION_MOVE:
                        float dy = e.getRawY() - downY;
                        if (!controller.isShown() && dy > 6) {
                            controller.show(true);
                            expandedOnce = true;
                        } else if (shownAtDown && controller.isShown() && dy > 40 && !expandedOnce) {
                            expandedOnce = true;
                            expandPanel(ctx);
                        } else if (dy < -24 && !collapsedOnce) {
                            collapsedOnce = true;
                            controller.hide();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        float upDy = e.getRawY() - downY;
                        if (!expandedOnce && !collapsedOnce) {
                            if (Math.abs(upDy) < 16) {
                                if (controller.isShown()) {
                                    postExpand(ctx);
                                } else {
                                    controller.show(true);
                                }
                            } else if (upDy > 40 && controller.isShown()) {
                                // 手势结束后再展开, 避免被手势尾巴收起
                                expandedOnce = true;
                                postExpand(ctx);
                            }
                        }
                        controller.onUserTouchEnd();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        controller.onUserTouchEnd();
                        return true;
                }
                return false;
            }
        });

        // 设置变更监听: 界面改开关即时生效
        final ContentResolver cr = ctx.getContentResolver();
        registerSettings(cr);
        ContentObserver observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                controller.applyMode(Settings.Global.getInt(cr, KEY_PEEK, 1) == 1);
        controller.bootHideRetry();
            }
        };
        cr.registerContentObserver(Settings.Global.getUriFor(KEY_PEEK), false, observer);
        controller.applyMode(Settings.Global.getInt(cr, KEY_PEEK, 1) == 1);
        controller.bootHideRetry();
        XposedBridge.log(TAG + ": status bar content injected, peek controller ready");
    }

    /** 读取设置, 并监听变化 */
    private static void registerSettings(final ContentResolver cr) {
        try {
            readSettings(cr);
            ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    try {
                        readSettings(cr);
                        XposedBridge.log(TAG + ": settings reloaded (trigger=" + sTriggerHeight
                                + " native=" + sLauncherNative + " fg=" + sLauncherForeground + ")");
                        if (sController != null) {
                            sController.setDesktopHidden(sLauncherNative && sLauncherForeground);
                            if (sController.isPanelOpen()) {
                                applyGapCompression(true);
                            }
                        }
                        applyBackGesture();
                        updateBackStripVisibility();
                        applyGestureNav(sSysuiCtx);
                        applyNavMode();
                    } catch (Throwable ignored) {
                    }
                }
            };
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_GAP_PERCENT), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_ROW_PERCENT), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_TRIGGER_HEIGHT), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_LAUNCHER_NATIVE), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_LAUNCHER_FG), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_BACK_GESTURE), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_BACK_WIDTH), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_GESTURE_NAV), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_NAV_HEIGHT), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_NAV_MODE), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_HINT_WIDTH), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_BACK_FIX), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_HINT_SHOW), false, observer);
            cr.registerContentObserver(Settings.Global.getUriFor(KEY_HIDE_OTHER_PAGES), false, observer);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": register settings failed: " + t);
        }
    }

    private static void readSettings(ContentResolver cr) {
        sGapPercent = Settings.Global.getInt(cr, KEY_GAP_PERCENT, DEFAULT_GAP_PERCENT);
        sRowPercent = Settings.Global.getInt(cr, KEY_ROW_PERCENT, DEFAULT_ROW_PERCENT);
        int th = Settings.Global.getInt(cr, KEY_TRIGGER_HEIGHT, TRIGGER_HEIGHT_PX);
        sTriggerHeight = Math.max(TRIGGER_HEIGHT_PX, Math.min(16, th));
        sLauncherNative = Settings.Global.getInt(cr, KEY_LAUNCHER_NATIVE, 1) == 1;
        // sLauncherForeground 由 SystemUI 轮询 isLauncherTop() 决定, 不再从设置读取(launcher 写入不可靠)
        sBackEnabled = Settings.Global.getInt(cr, KEY_BACK_GESTURE, 1) == 1;
        sGestureNavOn = Settings.Global.getInt(cr, KEY_GESTURE_NAV, 1) == 1;
        sNavMode3Key = Settings.Global.getInt(cr, KEY_NAV_MODE, 0) == 1;
        sBackFixCache = -1;
        sNavModeCache = -1;
        int nh = Settings.Global.getInt(cr, KEY_NAV_HEIGHT, 20);
        sNavHeightPx = Math.max(12, Math.min(24, nh));
        int hp = Settings.Global.getInt(cr, KEY_HINT_WIDTH, 60);
        sHintPercent = Math.max(40, Math.min(80, hp));
        sHintShow = Settings.Global.getInt(cr, KEY_HINT_SHOW, 1) == 1;
        sHideOtherPages = Settings.Global.getInt(cr, KEY_HIDE_OTHER_PAGES, 0) == 1;
        int bw = Settings.Global.getInt(cr, KEY_BACK_WIDTH, DEFAULT_BACK_WIDTH);
        sBackWidthPx = Math.max(BACK_EDGE_MIN, Math.min(BACK_EDGE_MAX, bw));
    }

    /**
     * 面板展开时压缩"组件上下间距"(只动 top/bottom margin 与 padding, 不动宽高/字号),
     * 让原始尺寸的内容也能完整显示; 收起时还原。
     */
    static void applyGapCompression(boolean open) {
        final View panel = sNotificationPanel != null ? sNotificationPanel : sStatusBarRoot;
        if (panel == null) return;
        final int percent = open ? sGapPercent : 100;
        try {
            compressTree(panel, Math.max(0, Math.min(100, percent)) / 100f);
            applyRowHeight(panel, open ? sRowPercent : 100);
            panel.requestLayout();
            XposedBridge.log(TAG + ": gap percent -> " + percent);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": gap compression failed: " + t);
        }
    }

    /** 压缩快捷开关"两排之间"的行高: 缩小分页容器高度, 两排图标就会靠得更近 */
    private static void applyRowHeight(View panel, int percent) {
        try {
            int pageId = panel.getContext().getResources()
                    .getIdentifier("tile_page", "id", "com.android.systemui");
            View page = pageId != 0 ? panel.findViewById(pageId) : null;
            if (page == null) return;
            View pager = (page.getParent() instanceof View) ? (View) page.getParent() : null;
            if (pager == null) return;
            ViewGroup.LayoutParams lp = pager.getLayoutParams();
            if (lp == null) return;
            if (sPagerOrigHeight <= 0) sPagerOrigHeight = pager.getHeight();
            if (sPagerOrigHeight <= 0) return;
            int pct = Math.max(50, Math.min(100, percent));
            int target = Math.round(sPagerOrigHeight * pct / 100f);
            if (lp.height != target) {
                lp.height = target;
                pager.setLayoutParams(lp);
            }
            XposedBridge.log(TAG + ": row height " + target + "px (" + pct + "%)");
        } catch (Throwable ignored) {
        }
    }

    private static void compressTree(View view, float factor) {
        if (view == null) return;
        try {
            int[] origin = sSpacingOrigins.get(view);
            if (origin == null) {
                origin = new int[]{view.getPaddingTop(), view.getPaddingBottom()};
                sSpacingOrigins.put(view, origin);
            }
            view.setPadding(view.getPaddingLeft(), Math.round(origin[0] * factor),
                    view.getPaddingRight(), Math.round(origin[1] * factor));
        } catch (Throwable ignored) {
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) view;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child == null) continue;
            try {
                ViewGroup.LayoutParams lp = child.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    int[] o = sSpacingOrigins.get(child);
                    if (o == null) {
                        o = new int[]{mlp.topMargin, mlp.bottomMargin};
                        sSpacingOrigins.put(child, o);
                    }
                    mlp.topMargin = Math.round(o[0] * factor);
                    mlp.bottomMargin = Math.round(o[1] * factor);
                    child.setLayoutParams(mlp);
                }
            } catch (Throwable ignored) {
            }
            compressTree(child, factor);
        }
    }

    private static void collapsePanel(Context ctx) {
        try {
            Object sm = ctx.getSystemService("statusbar");
            XposedHelpers.callMethod(sm, "collapsePanels");
            XposedBridge.log(TAG + ": collapse panels");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": collapse panels failed: " + t);
        }
    }

    private static void postExpand(final Context ctx) {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                expandPanel(ctx);
            }
        }, 150);
    }

    private static void expandPanel(Context ctx) {
        try {
            Object sm = ctx.getSystemService("statusbar");
            try {
                XposedHelpers.callMethod(sm, "expandNotificationsPanel");
            } catch (Throwable t1) {
                XposedHelpers.callMethod(sm, "expandPanels");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": expand panel failed: " + t);
        }
    }

    /* ---------------- 唤出控制器 ---------------- */

    private static volatile boolean sInjected;
    private static volatile int sBarShownWritten = -1;
    private static volatile long sPanelOpenAt;
    static class PeekController {
        private final ViewGroup root;
        private final View bar;
        private final Handler handler;
        private final WindowManager wm;

        private boolean peekEnabled = true;
        private boolean shown = false;
        private boolean panelOpen = false;
        private boolean touching = false;
        private boolean desktopHidden = false;

        private final Runnable autoHide = new Runnable() {
            @Override
            public void run() {
                hide();
            }
        };

        PeekController(ViewGroup root, View bar, Handler handler) {
            this.root = root;
            this.bar = bar;
            this.handler = handler;
            this.wm = (WindowManager) root.getContext().getSystemService(Context.WINDOW_SERVICE);
        }

        boolean isPeekEnabled() {
            return peekEnabled;
        }

        boolean isShown() {
            return shown;
        }
        boolean isDesktopHidden() {
            return desktopHidden;
        }


        boolean isPanelOpen() {
            return panelOpen;
        }

        int desiredHeight() {
            if (peekEnabled && !shown) {
                // 顶部不再常驻任何触摸条, 完全交给系统手势唤起
                return 0;
            }
            return BAR_HEIGHT_PX;
        }

        private void refreshHandle() {
            View h = sHandleView;
            if (h == null) return;
            // 只在桌面隐藏手柄; 面板打开时手柄会被全屏状态栏窗口盖住, 不用隐藏
            h.setVisibility(desktopHidden ? View.GONE : View.VISIBLE);
        }

        /** 桌面场景: 完全隐藏注入栏(窗口高度 0, 不抢 XTC 下拉手势) */
        void setDesktopHidden(boolean hidden) {
            if (desktopHidden == hidden) {
                refreshHandle();
                return;
            }
            desktopHidden = hidden;
            handler.removeCallbacks(autoHide);
            if (hidden) {
                if (!peekEnabled) {
                    // 常驻栏模式: 桌面也保持 48px
                    resize(BAR_HEIGHT_PX);
                    bar.setVisibility(View.VISIBLE);
                    shown = true;
                } else {
                    bar.setVisibility(View.GONE);
                    shown = false;
                    resize(0);
                }
            } else {
                applyMode(peekEnabled);
            }
            refreshHandle();
            XposedBridge.log(TAG + ": desktopHidden=" + hidden);
        }

        void applyMode(boolean peek) {
            peekEnabled = peek;
            if (peek) {
                hide();
            } else {
                handler.removeCallbacks(autoHide);
                resize(BAR_HEIGHT_PX);
                bar.setVisibility(View.VISIBLE);
                shown = true;
            }
        }

        /** panelOpen 可能因回调丢失而残留, 用窗口实际高度纠正 */
        void normalizePanelState() {
            if (!panelOpen) return;
            try {
                if (root.getHeight() <= BAR_HEIGHT_PX) {
                    panelOpen = false;
                }
            } catch (Throwable ignored) {
            }
        }

        /** 周期性状态校正: 根据窗口高度/面板可见性修正 panelOpen 与高度 */
        void reconcile() {
            try {
                int h = root.getHeight();
                boolean panelVis = false;
                View p = sNotificationPanel;
                if (p != null && p.getVisibility() == View.VISIBLE && p.getHeight() > 200) {
                    panelVis = true;
                }
                long now = android.os.SystemClock.uptimeMillis();
                if (panelOpen) {
                    if (h <= BAR_HEIGHT_PX && !panelVis) {
                        panelOpen = false;
                        XposedBridge.log(TAG + ": reconcile panelOpen -> false (h=" + h + ")");
                    } else if (now - sPanelOpenAt > 30000 && h <= BAR_HEIGHT_PX) {
                        panelOpen = false;
                        XposedBridge.log(TAG + ": reconcile panelOpen stale cleared");
                    }
                } else if (panelVis && h > BAR_HEIGHT_PX) {
                    onPanelOpen();
                }
                if (!panelOpen && !shown && !desktopHidden && h > BAR_HEIGHT_PX) {
                    resize(desiredHeight());
                }
            } catch (Throwable ignored) {
            }
        }

        void show(boolean auto) {
            XposedBridge.log(TAG + ": show auto=" + auto + " touching=" + touching + " desktop=" + desktopHidden);
            normalizePanelState();
            if (panelOpen || desktopHidden) return;
            resize(BAR_HEIGHT_PX);
            bar.setVisibility(View.VISIBLE);
            shown = true;
            writeBarShown(root.getContext(), true);
            handler.removeCallbacks(autoHide);
            if (peekEnabled && (auto || !touching)) {
                handler.postDelayed(autoHide, AUTO_HIDE_MS);
            }
        }

        void hide() {
            XposedBridge.log(TAG + ": hide panelOpen=" + panelOpen + " shown=" + shown + " h=" + root.getHeight());
            normalizePanelState();
            if (!peekEnabled) return;
            if (panelOpen) return;
            bar.setVisibility(View.GONE);
            shown = false;
            writeBarShown(root.getContext(), false);
            resize(0);
            handler.removeCallbacks(autoHide);
            refreshHandle();
        }

        /** 开机后状态栏可能被系统重新设为 48px, 多次重试隐藏 */
        void bootHideRetry() {
            final int[] delays = {1500, 4000, 8000, 15000, 30000, 60000};
            for (final int d : delays) {
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (peekEnabled && !panelOpen && !desktopHidden && !touching) {
                                hide();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }, d);
            }
        }
        void onUserTouchStart() {
            touching = true;
            handler.removeCallbacks(autoHide);
        }

        void onUserTouchEnd() {
            touching = false;
            normalizePanelState();
            if (peekEnabled && shown && !panelOpen) {
                handler.removeCallbacks(autoHide);
                handler.postDelayed(autoHide, AUTO_HIDE_MS);
            }
        }

        void onPanelOpen() {
            sPanelOpenAt = android.os.SystemClock.uptimeMillis();
            panelOpen = true;
            touching = false;
            // 面板自带时钟/电量头部, 隐藏注入的栏避免双状态栏重叠
            bar.setVisibility(View.GONE);
            hideOverlayBar();
            writeBarShown(root.getContext(), false);
            handler.removeCallbacks(autoHide);
            refreshHandle();
            // 压缩组件上下间距, 让原始尺寸的内容也能完整显示
            applyGapCompression(true);
            final View ccPanel = sNotificationPanel != null ? sNotificationPanel : sStatusBarRoot;
            if (ccPanel != null) {
                ccPanel.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        // applyControlCenterTiles(); // 暂缓: 第一版重叠, 待改 TileLayout 方案
                        // applyNotificationTweaks(); // 已撤回: 通知行调整会与原生布局冲突
                    }
                }, 250);
            }
        }

        void onPanelClosed() {
            panelOpen = false;
            touching = false;
            applyGapCompression(false);
            if (peekEnabled) {
                if (shown) {
                    bar.setVisibility(View.VISIBLE);
                    resize(BAR_HEIGHT_PX);
                    handler.removeCallbacks(autoHide);
                    handler.postDelayed(autoHide, AUTO_HIDE_MS);
                } else {
                    bar.setVisibility(View.GONE);
                    resize(desiredHeight());
                }
            } else {
                bar.setVisibility(View.VISIBLE);
                resize(BAR_HEIGHT_PX);
            }
            refreshHandle();
        }

        private void resize(final int px) {
            root.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        WindowManager.LayoutParams lp =
                                (WindowManager.LayoutParams) root.getLayoutParams();
                        if (lp != null && lp.height != px) {
                            lp.height = px;
                            wm.updateViewLayout(root, lp);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": resize failed: " + t);
                    }
                }
            });
        }
    }

    static class FaceView extends android.view.View {
        private final java.text.SimpleDateFormat hm =
                new java.text.SimpleDateFormat("HH:mm");
        private final java.text.SimpleDateFormat md =
                new java.text.SimpleDateFormat("M月d日");
        private final String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        private int color = FACE_COLOR_DEFAULT;
        private android.graphics.drawable.Drawable wp;
        private int battery = -1;
        private final android.os.Handler h =
                new android.os.Handler(android.os.Looper.getMainLooper());
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                invalidate();
                h.postDelayed(this, 15000);
            }
        };
        private final android.content.BroadcastReceiver br =
                new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context c, android.content.Intent i) {
                try {
                    int lvl = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                    int scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                    if (lvl >= 0 && scale > 0) battery = lvl * 100 / scale;
                    invalidate();
                } catch (Throwable ignored) {
                }
            }
        };

        FaceView(Context c) {
            super(c);
            try {
                if (Settings.Global.getInt(c.getContentResolver(), KEY_FACE_SHOW, 1) != 1) {
                    setVisibility(GONE);
                }
            } catch (Throwable ignored) {
            }
            try {
                color = Settings.Global.getInt(c.getContentResolver(),
                        KEY_FACE_COLOR, FACE_COLOR_DEFAULT);
            } catch (Throwable ignored) {
            }
            try {
                c.registerReceiver(br, new android.content.IntentFilter(
                        android.content.Intent.ACTION_BATTERY_CHANGED));
            } catch (Throwable ignored) {
            }
            h.postDelayed(tick, 15000);
        }

        /** 重新读取系统壁纸, 由桌面 onResume 触发 */
        void reload() {
            try {
                android.app.WallpaperManager wm =
                        (android.app.WallpaperManager) getContext()
                                .getSystemService(Context.WALLPAPER_SERVICE);
                wp = wm == null ? null : wm.getDrawable();
            } catch (Throwable t) {
                wp = null;
            }
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            super.onDraw(cv);
            android.graphics.Paint p = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(color);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            int w = getWidth();
            long now = System.currentTimeMillis();
            p.setShadowLayer(5f, 2f, 2f, 0xCC000000);
            p.setTextSize(82f);
            cv.drawText(hm.format(new java.util.Date(now)), w / 2f, 145f, p);
            p.setTextSize(25f);
            java.util.Calendar cal = java.util.Calendar.getInstance();
            String line = md.format(new java.util.Date(now)) + " "
                    + wd[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1];
            cv.drawText(line, w / 2f, 195f, p);
            p.setTextSize(23f);
            cv.drawText(battery >= 0 ? (battery + "%") : "--%", w / 2f, 225f, p);
        }
    }

    /** 在桌面根布局最底层插入表盘文字层 */
    private static View sPageWallpaper;
    private static final String PAGE_WP_TAG = "z8sbf_page_wp";

    /** 页面透明模式: 循环维持壁纸层与表盘文字可见性 */
    private static View sPageWallpaperView;

    /** 在窗口底层插入系统壁纸图层 */
    static void ensurePageWallpaper(android.app.Activity act) {
        try {
            if (sPageWallpaperView != null && sPageWallpaperView.getParent() != null) return;
            android.view.View decor = act.getWindow().getDecorView();
            if (!(decor instanceof android.view.ViewGroup)) return;
            android.view.ViewGroup dg = (android.view.ViewGroup) decor;
            android.widget.ImageView iv = new android.widget.ImageView(act);
            iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            boolean ok = false;
            try {
                android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(act);
                android.graphics.drawable.Drawable d = wm.getDrawable();
                if (d != null) {
                    iv.setImageDrawable(d);
                    ok = true;
                }
            } catch (Throwable ignored) {
            }
            if (!ok) return;
            dg.addView(iv, 0, new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            sPageWallpaperView = iv;
            XposedBridge.log(TAG + ": page wallpaper view added");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": page wallpaper failed: " + t);
        }
    }

    static void removePageWallpaper() {
        try {
            View v = sPageWallpaperView;
            if (v != null && v.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) v.getParent()).removeView(v);
            }
            sPageWallpaperView = null;
        } catch (Throwable ignored) {
        }
    }    private static volatile android.app.Activity sLauncherAct;
    private static volatile Object sPagePager;
    private static volatile boolean sPageObserverInstalled;

    /** 应用/取消页面透明(壁纸透出) */
    static void applyTransparencyNow(android.app.Activity act) {
        if (act == null) return;
        try {
            Context c = act;
            sLauncherAct = act;
            if (pageTransparentEnabled(c)) {
                ensurePageWallpaper(act);
                applyPageTransparency(act, c);
                updateFaceVisibility(act);
            }
        } catch (Throwable ignored) {
        }
    }

    private static volatile long sLastPageApplyAt;

    /** 页面切换后短时多次重应用(替代 700ms 轮询) */
    static void postApplyPageState() {
        final android.app.Activity act = sLauncherAct;
        if (act == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastPageApplyAt < 300) return;
        sLastPageApplyAt = now;
        final android.os.Handler h =
                new android.os.Handler(android.os.Looper.getMainLooper());
        for (final int delay : new int[]{0, 250, 700, 1500}) {
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    applyTransparencyNow(act);
                }
            }, delay);
        }
    }

    private static volatile boolean sPageScrolledHooked;

    /** 兜底: ViewPager.onPageScrolled 触发页面状态重应用 */
    static void hookPageScrolled(XC_LoadPackage.LoadPackageParam lp) {
        if (sPageScrolledHooked) return;
        sPageScrolledHooked = true;
        try {
            Class<?> vp = XposedHelpers.findClass(
                    "android.support.v4.view.ViewPager", lp.classLoader);
            for (final Method m : vp.getDeclaredMethods()) {
                if (!"onPageScrolled".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        postApplyPageState();
                    }
                });
            }
            XposedBridge.log(TAG + ": onPageScrolled hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": onPageScrolled hook failed: " + t);
        }
    }    /** 监听 ViewPager 页面切换 */
    static void registerPageChangeListener(Object pager, XC_LoadPackage.LoadPackageParam lp) {
        try {
            if (pager == null || sPagePager == pager) return;
            sPagePager = pager;
            Class<?> iface = Class.forName(
                    "android.support.v4.view.ViewPager$OnPageChangeListener",
                    false, lp.classLoader);
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    lp.classLoader, new Class<?>[]{iface},
                    new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                            if ("onPageSelected".equals(m.getName())) {
                                postApplyPageState();
                            }
                            return null;
                        }
                    });
            XposedHelpers.callMethod(pager, "addOnPageChangeListener", proxy);
            XposedBridge.log(TAG + ": page change listener installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": page change listener failed: " + t);
        }
    }

    /** 设置变化监听: 开关切换后立即重应用 */
    static void installPageTransparencyObserver(Context c) {
        if (c == null || sPageObserverInstalled) return;
        sPageObserverInstalled = true;
        try {
            c.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(KEY_PAGE_TRANSPARENT), false,
                    new android.database.ContentObserver(
                            new android.os.Handler(android.os.Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            XposedBridge.log(TAG + ": page transparent setting changed");
                            postApplyPageState();
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    /** 只有时钟页显示表盘文字 */
    private static void updateFaceVisibility(android.app.Activity act) {
        try {
            android.view.View face = act.findViewById(0);
            android.view.View content = act.findViewById(android.R.id.content);
            if (!(content instanceof android.view.ViewGroup)) return;
            android.view.ViewGroup cg = (android.view.ViewGroup) content;
            android.view.View pager = findViewByName(cg, "HomeViewPager");
            if (pager == null) return;
            int cur = (Integer) XposedHelpers.callMethod(pager, "getCurrentItem");
            Object adapter = XposedHelpers.callMethod(pager, "getAdapter");
            int clockIdx = -1;
            if (adapter != null) {
                int count = (Integer) XposedHelpers.callMethod(adapter, "getCount");
                for (int i = 0; i < count; i++) {
                    try {
                        Object item = XposedHelpers.callMethod(adapter, "getItem", i);
                        String cn = item == null ? "" : item.getClass().getName();
                        if (cn.contains("ClockFragment")) {
                            clockIdx = i;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            android.view.View faceView = findViewByTag(cg, FACE_TAG);
            if (faceView != null) {
                faceView.setVisibility(clockIdx >= 0 && cur == clockIdx
                        ? android.view.View.VISIBLE : android.view.View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static android.view.View findViewByName(android.view.View v, String name) {
        if (v == null) return null;
        if (v.getClass().getName().contains(name)) return v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.view.View r = findViewByName(g.getChildAt(i), name);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static android.view.View findViewByTag(android.view.View v, String tag) {
        if (v == null) return null;
        if (tag.equals(v.getTag())) return v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.view.View r = findViewByTag(g.getChildAt(i), tag);
                if (r != null) return r;
            }
        }
        return null;
    }
    /** 页面透明/透壁纸 */
    static boolean pageTransparentEnabled(Context c) {
        try {
            return c != null && Settings.Global.getInt(
                    c.getContentResolver(), KEY_PAGE_TRANSPARENT, 1) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    static void applyPageTransparency(android.app.Activity act, Context c) {
        if (act == null || c == null) return;
        if (!pageTransparentEnabled(c)) return;
        try {
            android.view.View root = act.getWindow().getDecorView();
            int n = clearPageBackground(root, 0);
            XposedBridge.log(TAG + ": page transparent applied n=" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": page transparent failed: " + t);
        }
    }

    private static int clearPageBackground(android.view.View v, int depth) {
        if (v == null || depth > 14) return 0;
        int n = 0;
        try {
            String cn = v.getClass().getName();
            if (cn.contains("SlideBackgroundView")) {
                v.setVisibility(View.GONE);
                n++;
            } else if (cn.contains("HomeViewPager")) {
                for (java.lang.reflect.Field f : v.getClass().getDeclaredFields()) {
                    if (f.getType() == android.graphics.Bitmap.class) {
                        f.setAccessible(true);
                        f.set(v, null);
                    }
                }
                v.setBackground(null);
                v.invalidate();
                n++;
            } else if (cn.contains("FrameViewGroup")) {
                v.setBackground(null);
                n++;
            }
        } catch (Throwable ignored) {
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                n += clearPageBackground(g.getChildAt(i), depth + 1);
            }
        }
        return n;
    }
    private static void installFace(android.app.Activity act) {
        try {
            android.view.ViewGroup content =
                    (android.view.ViewGroup) act.findViewById(android.R.id.content);
            if (content == null) return;
            android.view.View old = content.findViewWithTag(FACE_TAG);
            if (old instanceof FaceView) {
                ((FaceView) old).reload();
                return;
            }
            FaceView fv = new FaceView(act);
            fv.setTag(FACE_TAG);
            content.addView(fv, 0, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            XposedBridge.log(TAG + ": watch face installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": watch face install failed: " + t);
        }
    }
    private void hookSmsDeliveryBridge(XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> ams = XposedHelpers.findClass(
                    "com.android.server.am.ActivityManagerService", lp.classLoader);
            int n = 0;
            for (final java.lang.reflect.Method m : ams.getDeclaredMethods()) {
                if (!"broadcastIntentLocked".equals(m.getName())) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            mirrorSmsDeliver(param.args);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            }
            XposedBridge.log(TAG + ": sms deliver bridge hook x" + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": sms deliver bridge hook failed: " + t);
        }
    }

    private static volatile String sLastMirroredSms;

    private static void mirrorSmsDeliver(Object[] args) {
        android.content.Intent intent = null;
        for (Object a : args) {
            if (a instanceof android.content.Intent) { intent = (android.content.Intent) a; break; }
        }
        if (intent == null) return;
        if (!"android.provider.Telephony.SMS_DELIVER".equals(intent.getAction())) return;
        try {
            android.content.Context sysCtx = null;
            try {
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object cur = XposedHelpers.callStaticMethod(at, "currentActivityThread");
                if (cur != null) {
                    sysCtx = (android.content.Context) XposedHelpers.callMethod(cur, "getSystemContext");
                }
            } catch (Throwable ignored) {
            }
            if (sysCtx == null) return;
            String def = android.provider.Settings.Secure.getString(
                    sysCtx.getContentResolver(), "sms_default_application");
            if (!"com.jm.message".equals(def)) return;
            android.os.Bundle ex = intent.getExtras();
            if (ex == null) return;
            Object[] pdus = (Object[]) ex.get("pdus");
            if (pdus == null || pdus.length == 0) return;
            String fmt = ex.getString("format");
            StringBuilder body = new StringBuilder();
            String address = null;
            long ts = 0;
            for (Object p : pdus) {
                android.telephony.SmsMessage sm = (fmt != null)
                        ? android.telephony.SmsMessage.createFromPdu((byte[]) p, fmt)
                        : android.telephony.SmsMessage.createFromPdu((byte[]) p);
                if (address == null) {
                    address = sm.getDisplayOriginatingAddress();
                    ts = sm.getTimestampMillis();
                }
                body.append(sm.getMessageBody());
            }
            if (address == null) return;
            String key = address + "|" + body + "|" + ts;
            if (key.equals(sLastMirroredSms)) return;
            android.database.Cursor c = sysCtx.getContentResolver().query(
                    android.net.Uri.parse("content://sms"), new String[]{"_id"},
                    "address=? AND body=? AND date=?",
                    new String[]{address, body.toString(), String.valueOf(ts)}, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) { c.close(); return; }
                } catch (Throwable ignored) {
                } finally {
                    try { c.close(); } catch (Throwable ignored) {}
                }
            }
            sLastMirroredSms = key;
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("address", address);
            v.put("body", body.toString());
            v.put("type", 1);
            v.put("date", ts > 0 ? ts : System.currentTimeMillis());
            v.put("read", 0);
            v.put("thread_id", 1);
            android.net.Uri u = sysCtx.getContentResolver().insert(
                    android.net.Uri.parse("content://sms"), v);
            XposedBridge.log(TAG + ": mirrored SMS_DELIVER from " + address + " -> " + u);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": mirror sms failed: " + t);
        }
    }
}
