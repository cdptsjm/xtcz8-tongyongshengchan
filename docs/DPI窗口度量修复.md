# v3.4.57：保留 App Settings DPI 的窗口度量修复

## 问题

App Settings 通过 `Context.createConfigurationContext()` 修改每应用的
`Configuration.densityDpi`，但没有同步 `screenWidthDp/screenHeightDp`。
Z8 的原生配置是 320×360px、320dpi、宽 160dp、高 165dp；若某应用手填 120dpi：

- 实测应用 `DisplayMetrics.widthPixels × heightPixels` 仍是物理 `320×360`，
  但 `Configuration.screenWidthDp × density` 算出的逻辑范围是
  `160×0.75 = 120px`、`165×0.75 ≈ 124px`；
- 应用真正铺满 Activity 时窗口仍由 WMS 按物理 320×360px 给出；
- 依赖 `Configuration.screenWidthDp × density` 计算窗口上限的应用（淘宝等
  Dialog/Popup）于是请求 120×124px 的小 Surface，而按密度排版的 Dialog
  内容可宽约 218px，右侧和底部被自己的 Surface 裁掉。

该问题与具体应用无关，只要应用使用了 App Settings 的自定义 DPI 并创建
Dialog、Popup、AlertDialog 等子窗口，都可能触发。

## 修复

新增 `DpiMetricsCompat`，在 `ContextWrapper.attachBaseContext` 返回之后检查：

1. 应用当前 `densityDpi` 必须与系统 `Resources.getSystem()` 的密度不同；
2. 应用当前 `screenWidthDp × density`、`screenHeightDp × density` 算出的逻辑
   像素范围必须与物理屏尺寸不一致。

只有同时满足时，保留应用选定的 `densityDpi/density/scaledDensity`，把
`screenWidthDp/screenHeightDp/smallestScreenWidthDp` 修成：

```
widthDp  = round(物理宽px / (dpi / 160))
heightDp = round(物理高px / (dpi / 160))
```

并把一致的 dp 边界写回 `Resources`，同时确保 `DisplayMetrics` 的物理像素宽高
为 320×360。例如 120dpi：

- `widthDp = round(320 / 0.75) = 427`
- `heightDp = round(360 / 0.75) = 480`
- `smallestScreenWidthDp = 427`
- `densityDpi` 仍是 120，`density` 仍是 0.75，`scaledDensity` 仍随字体缩放

不会读取、改写或删除 App Settings 的 `ModSettings`，也不会改变用户填写的 DPI。
系统进程 `android`、SystemUI 和本模块自身跳过；没有自定义密度的应用不处理。
若 ROM 的 `Resources.updateConfiguration()` 未接受写回值，代码会再直接校准
`DisplayMetrics.widthPixels/heightPixels` 及同一份 Configuration 的对应字段。

## 诊断与关闭

- Xposed 日志标记：`Z8StatusBarFix.DpiMetrics`
- 每进程首次成功修复的实测日志示例：
  `probe com.taobao.taobao ctx=TaobaoApplication enabled=true cfgDpi=120 dmDpi=120 density=0.75 px=320x360 dp=160x165 sw=160 sysDpi=320 sysPx=320x360`
  `fixed com.taobao.taobao dpi=120 cfgPx=120x124 dmPx=320x360 -> 320x360 dp=427x480 sw=427 density=0.75`
- 运行期关闭（修改设置后需强制停止/重开目标应用或重启，模块每进程只读一次）：
  `adb shell settings put global z8sbf_dpi_metrics_fix 0`
- 恢复：
  `adb shell settings put global z8sbf_dpi_metrics_fix 1`

## 已验证

- `DpiMetricsMathTest`：26 项纯计算断言通过（120/160/200/240/480dpi、幂等、
  非自定义密度、非法尺寸，以及“DisplayMetrics 像素正确但 Configuration dp 错”的场景）。
- Android 8.1 API 编译、D8、签名通过，APK 版本为 v3.4.57 / versionCode 75。
- APK SHA-256：`AA67431EBF5599971E5DB2C9299D85F313C860A0C629D5CC91147152DFBDF58F`
- 经 SSH 在远程 Z8 上安装并重启，日志已确认 11 次成功修复，覆盖
  `com.taobao.taobao`（120dpi）、`com.android.settings`（150dpi）、
  `com.android.phone`、`com.google.android.deskclock`、
  `com.google.android.apps.photosgo`、`com.android.packageinstaller`（200dpi）。
- 淘宝隐私弹窗的 WMS 窗口由修复前 `Requested 120×124、frame [100,118][220,242]`
  变为 `Requested 218×360、frame [51,0][269,360]`，右侧和底部文本/按钮完整可见。
  系统桌面与 150dpi 的系统设置界面也已实机检查正常。
- 设备上的 `ModSettings.xml` 未修改：淘宝 `/dpi=120`、系统设置 `/dpi=150`、
  Chrome `/dpi=200` 均保持原值。

修复后淘宝隐私弹窗实拍：

![修复后的淘宝隐私弹窗](DPI窗口度量修复-v3.4.57.png)

## 上线后的只读验收

1. 重开一个手填过 DPI 的应用，确认模块日志出现 `fixed <包名> ... -> 320x360`。
2. 检查 Dialog 的 WMS 窗口：应以内容实际需要为上限，而非固定的 120×124。
   淘宝 120dpi 下已实测为 `218×360`，文本自动换行、按钮可见。
3. 如要临时关闭兼容层，可执行诊断与关闭一节的 settings 命令并重启目标应用。
