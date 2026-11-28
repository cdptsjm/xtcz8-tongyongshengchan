# Z8 StatusBarFix v3.2

## 新增 / 修复

### 桌面页面统一开关
- 「隐藏其他桌面页面」：只保留 联系人 / 表盘 / 应用，其余页面隐藏
- 页面过滤在列表设置层生效，并做轻量重应用（仅在页数不一致时刷新）

### 伪装登录补全
- hook `GeniusAccount.getIsLogin`、`BindStateServiceImpl.isBind`、`bii` 静态绑定方法
- 表盘「未绑定」角标由系统属性 `persist.sys.bindstatus` 驱动，Magisk 模块 `service.sh` 在开机时按开关设置该属性

### 联系人页（系统通讯录）
- 联系人页显示系统通讯录（依赖绑定状态：未绑定时桌面会跳过联系人列表渲染）
- 添加联系人写入系统通讯录
- 编辑模式删除按钮：进行中（尚未完成）

### 稳定性
- 定位并修复 SystemUI 反复崩溃（导航栏窗口 addView 被跳过导致 removeView 异常）；导航栏隐藏改由 systemplus 负责
- 时钟崩溃修复（ROM 无 shortcut 服务导致的 ShortcutManager NPE）
- 桌面 `:push` 进程启动前台服务超时的 ANR 不再弹窗

## 安装
1. Magisk 刷入 `Z8StatusBarFix_magisk.zip`
2. adb 安装 `statusbarfix.apk` 并在 EdXposed 中启用