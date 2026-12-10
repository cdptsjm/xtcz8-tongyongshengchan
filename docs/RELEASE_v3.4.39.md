# StatusBarFix / z8综合修复 v3.4.39 发行说明

> versionCode 57 / versionName 3.4.39

## 新增：AOSP 风格锁屏（systemplus 式移植）

- 在 SystemUI 进程内自建锁屏窗口（TYPE_KEYGUARD），不启用 framework 的 AOSP Keyguard
- 内容：时间 / 日期 / 电量 / 「上滑解锁」提示 / XTC 原版圆环锁图标
- 背景：自绘系统壁纸 + 半透明遮罩，锁屏不再透出当前应用界面
- 动画：待机静止；拖动时图标跟随手指上移并淡出；上滑超过阈值飞出解锁，否则回弹
- 默认开启，可在 `Settings.Global` 用 `z8sbf_aosp_lock=0` 关闭（恢复 XTC 锁屏）

## 修复：熄屏时间被 XTC 改写

- 拦截所有 `com.xtc.*` 进程对 `screen_off_timeout` 的写入
- 拦截 XTC 自己的熄屏计时器（`com.xtc.i3launcher.bhu.a(Context,long)` 等）
- 熄屏时间以 LineageOS/系统设置为准，重启后不再被改回 30 秒

## 修复：壁纸被 XTC 动态壁纸接管

- hook `WallpaperManagerService.bindWallpaperComponentLocked`
- XTC 请求其动态壁纸时替换为原生 `com.android.systemui/.ImageWallpaper`

## 其他

- 控制中心开关改为 3×2、74×100px；亮度条下移不重叠
- 模块名：`z8综合修复`
- AOSP Keyguard 实验代码保留但默认关闭（`z8sbf_keyguard_probe` 默认 0）
