# Z8 StatusBarFix v3.0

XTC Z8 手表（Android 8.1 / 320x360 / msm8937）的 EdXposed + Magisk 模块。

## 功能

### 状态栏
- 注入状态栏内容（时钟 / 电量）
- 顶部下滑唤出状态栏，4 秒自动收起；再次下滑展开控制中心
- 采用系统 transient bar 机制（`StatusBarController.showTransient`），保证窗口 / 策略 / insets 一致

### 手势
- 左侧边缘返回手势（宽度 4–16px 可调），跟手箭头
- 手势导航：底部上滑回主页 / 上滑停顿进最近任务；提示条长度可调（屏宽 40%–80%）
- 3 键 / 手势导航可切换
- 返回键修复：开启时用系统层 BACK 键注入，关闭时用应用广播

### 系统修复
- 内部存储 DocumentsProvider（ROM 缺失 ExternalStorageProvider）
- 停用 `xtcpartitionverify`（空二进制导致 init 无限重启，常驻 ~23% CPU）
- 修复 Settings 默认应用页崩溃
- Chrome 命令行缩放参数

## 文件

- `Z8StatusBarFix_magisk.zip` — Magisk 模块（系统级修改：存储 provider、Chrome 参数、停用 verifier）
- `statusbarfix.apk` — EdXposed 模块本体（需通过 adb 安装，模块脚本不安装 XP 模块）

## 安装

1. Magisk 刷入 `Z8StatusBarFix_magisk.zip` 并重启
2. adb 安装 EdXposed 模块 APK，并在 EdXposed 管理器启用
3. 打开模块设置页按需配置

## 注意

- 仅针对 XTC Z8（Android 8.1）验证
- 修改系统前请确保有恢复手段