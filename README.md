# Z8 StatusBarFix

XTC Z8 手表（Android 8.1，320x360 @320dpi）的 EdXposed 模块 + Magisk 模块合集。

## 功能

### 状态栏
- 注入状态栏内容（时钟 / 电量）
- 顶部下滑唤出状态栏，4 秒自动收起；再次下滑展开控制中心
- 使用系统 transient bar 机制（`StatusBarController.showTransient`）保证窗口 / 策略 / insets 一致

### 手势
- 左侧边缘返回手势（宽度 4–16px 可调），带跟手箭头
- 手势导航（Android 10 风格）：底部上滑回主页、上滑停顿进最近任务，提示条长度可调（屏宽 40%–80%）
- 可切换 3 键导航 / 手势导航
- 返回键修复：开启后用系统层 BACK 键注入执行返回，关闭则用应用广播

### 系统修复
- 内部存储 DocumentsProvider（ROM 删除了 ExternalStorageProvider）
- 停用 xtcpartitionverify（空二进制导致 init 无限重启，常驻 ~23% CPU）
- 修复 Settings 默认应用页崩溃（缺失 weather part / search 服务）
- Chrome 适配（命令行缩放参数）

## 目录结构

```
src/                 EdXposed 模块源码（HookMain / MainActivity）
stub/                Xposed API 编译桩
storage-provider/    内部存储 DocumentsProvider 源码
magisk_module/       Magisk 模块（系统级修改，不含 XP 模块安装）
scripts/             构建 / 安装脚本（Windows PowerShell）
docs/                修复验证与诊断文档
```

## 构建

需要：
- JDK 17
- Android SDK build-tools（aapt2 / d8 / apksigner / zipalign）
- android-8.1.0 的 android.jar
- 一个 debug 签名密钥（默认 `toolchain/debug.jks`，口令 `android`）

```powershell
# 构建 EdXposed 模块 APK + 打包 Magisk 模块
.\scripts\build_and_package.ps1

# 安装 EdXposed 模块（adb + 修复 EdXposed modules.list）
.\scripts\build_and_package.ps1 -InstallXposed

# 安装 Magisk 模块
.\scripts\build_and_package.ps1 -InstallModule
```

脚本内的工具链路径为作者本机路径（`D:\mindows\work\toolchain`），使用前请按需修改。

## 说明

- 本项目针对特定 ROM（XTC Z8，Android 8.1），部分 hook 依赖该 ROM 的类名/行为
- 修改系统前请确保有 Magisk 与可用的恢复手段
## 同步到 GitHub

```powershell
.\scripts\push.ps1 -Message "update"
```

脚本会通过 Windows OpenSSH 的密钥（默认 `D:\mindows\work\_anr\sshkey\key`，可用环境变量 `GIT_SSH_KEY` 覆盖）提交并推送。
## 发布 Release

```powershell
# 需要 Node（--use-system-ca）与 GitHub token（存放在仓库外的 D:\mindows\work\.github\config.json）
node --use-system-ca .\scripts\github_release.js v3.0 Z8StatusBarFix_magisk.zip statusbarfix.apk
```

脚本会创建对应 tag 的 Release，并上传 zip 与 apk 作为附件。token 只从环境变量 `GITHUB_TOKEN` 或仓库外的配置文件读取，不会提交到仓库。