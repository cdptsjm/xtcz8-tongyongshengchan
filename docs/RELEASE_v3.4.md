# Z8 StatusBarFix v3.4

## 壁纸接管（原生壁纸方案）

- 拦截 `WallpaperManagerService.setWallpaperComponent`：阻止 XTC 用动态表盘壁纸接管系统壁纸
- 拦截 `setWallpaper` / `clearWallpaper`（仅对 `com.xtc.*` 调用方）：阻止 `com.xtc.xws` 在开机/重启后把壁纸写成黑图
- 壁纸完全由系统原生 `ImageWallpaper` 渲染（无自绘、无拉伸变形、无额外性能开销）
- 桌面表盘文字层保留：时间 / 日期 星期 / 电量，颜色可配置，带阴影

## 稳定性

- 解决「重启后壁纸 2 秒变黑」问题
- 壁纸与触控在重启后均正常

## 安装

1. Magisk 刷入 `Z8StatusBarFix_magisk.zip`
2. adb 安装 `statusbarfix.apk` 并在 EdXposed 中启用
3. 重启设备