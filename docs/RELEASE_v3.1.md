# Z8 StatusBarFix v3.1

## 新增

### 联系人页接入系统通讯录（方案 B）
- 桌面联系人页改为显示 Android 系统通讯录（`ContactsContract`），不再依赖 XTC IM 好友数据
- 进入联系人页自动刷新
- 点击联系人 → XTC 原生拨号确认框 → 正常呼出
- 添加联系人：保留 XTC 的添加界面，保存时写入系统通讯录

### 全局伪装已登录（开关）
- `GeniusAccount.getIsLogin()` → 1
- `bii.m2348a()` → true
- `persist.sys.bindstatus` → true
- 用于无法登录 XTC 账号的设备（表盘「未绑定」角标消失）

### 导航提示线开关
- 新增「显示导航提示线」开关（关闭后底部手势提示线不显示）
- 「提示条长度」为屏宽 40%–80% 可调

### 精简桌面页面（开关）
- 开启后桌面只保留：联系人 / 表盘 / 应用

## 修复
- 注入联系人缺少字段导致的 `NullPointerException`（拨号确认框崩溃）
- 注入联系人显示「审核中」角标的问题

## 安装
1. Magisk 刷入 `Z8StatusBarFix_magisk.zip`
2. adb 安装 `statusbarfix.apk` 并在 EdXposed 中启用
3. 模块设置页按需配置