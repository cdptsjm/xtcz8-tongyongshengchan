# StatusBarFix v3.4.25 发行说明

> versionCode 43 / versionName 3.4.25

## 新增

### 1. Microsoft RDP 兼容（修复打不开）
- 该 ROM 缺少 `AccountManagerService`，RDP 启动时 `AccountManager.getAccountsByType()` 空指针崩溃
- 模块为 `com.microsoft.rdc.android` 注入**空账号桩**：hook `ContextImpl.getSystemService("account")`，用动态代理构造空 `AccountManager`
- 验证：RDP 正常进入首次运行引导页

### 2. 全局 ShortcutManager 空桩
- 该 ROM 裁剪了 shortcut 服务，`getSystemService(SHORTCUT_SERVICE)` 返回 null
- 模块为所有进程尝试注入空 `ShortcutManager` 桩（受框架类缺失限制，部分应用仍需 APK 补丁，见下）

### 3. Google Fit 账号兼容（部分）
- 为 `com.google.android.apps.fitness` 注入空账号桩并跳过 `efk.b` 账号监听注册
- 仍无法运行：应用依赖 Wearable Support Library（`com.google.android.wearable` 共享库），该 ROM 不存在

## 调整

- 移除逐进程诊断日志（`pkg=...`），减少 logcat 噪音

## 相关外部修复（不包含在模块内）

### RealVNC Viewer
- 崩溃点 3 处，均因 `ShortcutManager` 为 null：
  - `w2.v1.a` — `getMaxShortcutCountPerActivity`
  - `w2.v1.b` — `reportShortcutUsed`
  - `v2.l.j` — `getPinnedShortcuts` / `getDynamicShortcuts`
- 处理方式：APK 反编译补丁，空判断后跳过
- 产物：`realvnc_patched.apk`（根目录）

## 已知限制

- Google Fit（Wear 版）无法在缺少 Wearable 共享库的 ROM 上运行
- ShortcutManager 桩依赖框架 `IShortcutService` 类；若该类被完全移除则无法构造，需 APK 补丁

## 安装

```powershell
adb install -r statusbarfix.apk
adb reboot
```

## 发行资产

| 文件 | 说明 |
|---|---|
| `statusbarfix.apk` | 模块本体（v3.4.25 / versionCode 43） |
| `Z8StatusBarFix_magisk.zip` | Magisk 模块包 |
| `RealVNC_Patched_v4.9.2.apk` | RealVNC Viewer 小屏/ShortcutManager 兼容补丁版 |
| `Pedometer_v1.0.apk` | 自研轻量计步 App（步数/距离/心率/厂商传感器页） |