# Z8 StatusBarFix v3.3

## 新增

### 桌面表盘文字
- 在桌面根布局最底层注入自绘文字层：时间（时:分）、日期、星期、电量百分比
- 文字带阴影，默认颜色 Windows 蓝 `#0078D7`，可在模块设置中切换 7 种预设色
- 可在设置中关闭「显示表盘文字」
- 文字层自绘系统壁纸，避免桌面黑底遮挡壁纸

### 静态壁纸接管
- 拦截 `WallpaperManagerService.setWallpaperComponent`，阻止 XTC 动态表盘壁纸覆盖用户设置的静态壁纸
- 在 LineageOS 设置里设置的图片壁纸可长期生效（需在模块更新后重新设置一次）

### 桌面看门狗（防「整屏点不动」）
- 桌面发生输入 ANR 时自动强制重启桌面进程，触摸随即恢复
- 覆盖 `AppErrors.handleShowAnrUi` 与 ANR 弹窗两条路径

## 修复

### 安装器（应用商店/浏览器安装 APK 打不开）
- 放行 `REQUEST_INSTALL_PACKAGES` 权限校验（`PackageManagerService` 系列方法）
- `content://` 安装意图自动转为本地文件后再分发
- 解决「打开安装界面立刻消失」的问题

### 时钟
- 补充 `aue.a()`（`ShortcutManager.updateShortcuts` 空指针）崩溃路径

### 其他
- 新增 AOSP 风格「通讯录」应用（列表/详情/编辑/删除，添加后通知桌面刷新）

## 安装

1. Magisk 刷入 `Z8StatusBarFix_magisk.zip`
2. adb 安装 `statusbarfix.apk` 并在 EdXposed 中启用
3. 重启设备

> 升级后建议到「设置 → 显示 → 壁纸」重新设置一次静态壁纸。