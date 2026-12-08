# Z8 StatusBarFix v3.4.2

## 修复

### 桌面页面开机不自动折叠
- 修复开机后桌面显示大量页面、需按 HOME 才恢复为 3 页的问题
- 原因：页面过滤钩子在 `sLauncherCtx` 尚未初始化时直接跳过
- 修复：增加 `AndroidAppHelper.currentApplication()` 兜底 Context，开机首次设置页面列表即完成过滤

### 移除 IM 推送服务（:push）
- 拦截 `PushServiceManager.startForegroundService/bindService`，`:push` 进程不再拉起
- 开机 ANR 链路第一环（`startForegroundService did not call startForeground`）彻底消除
- 释放约 55MB 内存

### 壁纸服务裁剪
- 拦截 XTC 壁纸重启处理器 `bbu.a()`，阻止其周期性重设壁纸
- 拦截 `com.xtc.xws` 服务启动

## 新增

- 设置项：禁用 IM 推送服务（默认开）、开机看门狗（默认开）
- 开机看门狗：桌面进程被 SIGSTOP（状态 t）时自动重启恢复触控
- 构建脚本：`scripts/bump_version.ps1` 自动递增版本号

## 版本

- versionCode 20 / versionName 3.4.2

## 安装

1. Magisk 刷入 `Z8StatusBarFix_magisk.zip`
2. adb 安装 `statusbarfix.apk` 并在 EdXposed 中启用
3. 重启设备