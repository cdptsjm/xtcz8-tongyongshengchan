# 通知行完整 View 树（实测）

- 设备：Z8 手表 320×360 @320dpi
- 抓取方式：`uiautomator dump` + 解析
- 样本通知：时钟 App「计时器」（含两个动作按钮、展开态）
- 层级根：`notification_stack_scroller`

## 树状结构

```
ScrollView [0,0][320,360] id=notification_stack_scroller
└─ ExpandableNotificationRow [0,155][320,267]        ← 行高 112px，全宽
   ├─ View [0,155][320,267] id=backgroundNormal      ← 背景（可改）
   ├─ FrameLayout [0,155][320,267] id=expanded
   │  └─ FrameLayout id=status_bar_latest_event_content
   │     ├─ FrameLayout [0,155][320,267] id=actions_container
   │     │  └─ LinearLayout id=actions
   │     │     ├─ Button [8,163][112,259]  id=action0  text=开始   (104×96)
   │     │     └─ Button [120,163][312,259] id=action0 text=重置   (192×96)
   │     └─ LinearLayout [0,155][320,251] id=notification_action_list_margin_target
   │        └─ FrameLayout [0,155][320,251]
   │           ├─ ViewGroup [0,155][320,251] id=notification_header
   │           │  ├─ ImageView [32,185][68,221] id=icon            (36×36)
   │           │  ├─ TextView [80,186][128,219] id=app_name_text   text=时钟
   │           │  └─ TextView [136,188][180,218] id=time           text=1分钟前
   │           └─ LinearLayout [32,155][288,229] id=notification_main_column
   │              └─ LinearLayout [32,155][288,229]
   │                 ├─ Chronometer [32,155][288,191] text=00:06
   │                 └─ TextView [32,191][288,229] text=已暂停
   ├─ FrameLayout [0,155][320,267] id=fake_shadow
   ├─ FrameLayout [0,227][320,267]
   │  ├─ FrameLayout [0,227][320,267] id=content               ← 40px 内容区
   │  └─ FrameLayout [0,227][320,267] id=fake_shadow
   └─ FrameLayout [0,268][320,328]
      └─ Button [200,268][310,328] id=dismiss_text text=全部清除 (110×60)
```

## 关键尺寸

| 元素 | 当前值 |
|---|---|
| 通知行 | 全宽 320 × 112px |
| 动作按钮 | 高 96px（占满整行） |
| 图标 | 36×36 |
| 应用名 / 时间 | 39px 高 |
| 正文/内容区 | 40px |
| 「全部清除」 | 110×60 |

## 结论（用于改样式）

1. 行高由**动作按钮高度（96px）**撑起；要压行高，必须同时压动作按钮
2. 背景是 `backgroundNormal`，可直接改（当前透明）
3. 左右边距实际为 0（行本身全宽），要留白需改行的 padding 或背景 insets
4. 行间距为 0（无 margin）
5. 图标 36×36、标题行高 39，可等比缩小

## 建议改动（行高 64px 方案）

- 动作按钮高度：96 → 36
- 图标：36 → 28
- 标题/内容字号：11px / 10px
- 行高：112 → 64
- 背景：保持原生（按你要求不改）
