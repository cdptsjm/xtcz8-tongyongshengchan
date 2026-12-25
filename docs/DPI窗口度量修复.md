# v3.4.55：保留 App Settings DPI 的窗口度量修复

## 问题

App Settings 通过 `Context.createConfigurationContext()` 修改每应用的
`Configuration.densityDpi`，但没有同步 `screenWidthDp/screenHeightDp`。
Z8 的原生配置是 320×360px、320dpi、宽 160dp、高 165dp；若某应用手填 120dpi：

- 应用看到的像素范围变成 `160×0.75 = 120px`、`165×0.75 ≈ 124px`；
- 应用真正铺满 Activity 时窗口仍由 WMS 按物理 320×360px 给出；
- Dialog/Popup 以应用自己的 `DisplayMetrics` 为上限测量，于是建成 120×124px
  的小 Surface，而按密度排版的 Dialog 内容可宽约 218px，右侧和底部被自己的
  Surface 裁掉。

该问题与具体应用无关，只要应用使用了 App Settings 的自定义 DPI 并创建
Dialog、Popup、AlertDialog 等子窗口，都可能触发。

## 修复

新增 `DpiMetricsCompat`，在 `ContextWrapper.attachBaseContext` 返回之后检查：

1. 应用当前 `densityDpi` 必须与系统 `Resources.getSystem()` 的密度不同；
2. 应用当前 `DisplayMetrics.widthPixels × heightPixels` 必须与物理屏尺寸不一致。

只有同时满足时，保留应用选定的 `densityDpi/density/scaledDensity`，把
`screenWidthDp/screenHeightDp/smallestScreenWidthDp` 修成：

```
widthDp  = round(物理宽px / (dpi / 160))
heightDp = round(物理高px / (dpi / 160))
```

并把这套一致的 dp 边界和物理像素宽高写回 `Resources`。例如 120dpi：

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
- 每进程首次成功修复的预期日志示例：
  `fixed com.taobao.taobao dpi=120 px=120x124 -> 320x360 dp=427x480 sw=427 density=0.75`
- 运行期关闭（修改设置后需强制停止/重开目标应用或重启，模块每进程只读一次）：
  `adb shell settings put global z8sbf_dpi_metrics_fix 0`
- 恢复：
  `adb shell settings put global z8sbf_dpi_metrics_fix 1`

## 已验证

- `DpiMetricsMathTest`：22 项纯计算断言通过（120/160/200/240/480dpi、幂等、
  非自定义密度和非法尺寸跳过）。
- Android 8.1 API 编译、D8、签名通过，APK 版本为 v3.4.55 / versionCode 73。
- APK SHA-256：`1F4910FD161E433354DFB82CABAE66AA84A7671941B28ED2A21FDBFEB88082A1`
- 设备断线期间无法做运行时与界面验证；该修复需上线后安装新 APK 并查看上述日志。

## 上线后的只读验收

1. 重开一个手填过 DPI 的应用，确认模块日志出现 `fixed <包名> ... -> 320x360`。
2. 打开其 Dialog，`uiautomator dump` 中该窗口根节点宽度应接近
   `round(物理宽 / density)`，不再是 120px（120dpi 时约 218px），窗口应居中且文本完整。
3. 若日志中的 `->` 后仍为 120x124，说明该 ROM 连直接校准的 DisplayMetrics 也被
   后续流程覆盖，需要改用基于 `ResourcesManager`/`ConfigurationContext` 的后续
   兜底方案；不要继续逐个应用做弹窗缩放。
