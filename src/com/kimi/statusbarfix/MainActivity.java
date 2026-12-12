package com.kimi.statusbarfix;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 模块设置界面(简洁版, 适配 320x360 手表屏)。
 * 配置写入 Settings.Global, hook 侧通过 ContentObserver 实时生效。
 */
public class MainActivity extends Activity {

    private static final int BG = 0xFF121212;
    private static final int CARD = 0xFF1E1E1E;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int SUB = 0xFF9E9E9E;
    private static final int ACCENT = 0xFF4FC3F7;
    private static final int DEFAULT_GAP = 30;

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, dp(20), pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("Z8 状态栏修复");
        title.setTextColor(TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setSingleLine(true);
        title.getPaint().setFakeBoldText(true);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("EdXposed 模块");
        sub.setTextColor(SUB);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.setMargins(0, dp(2), 0, dp(16));
        root.addView(sub, subLp);

        addSection(root, "状态栏");
        addSwitch(root, "下滑唤出", "状态栏默认隐藏，从顶部下滑唤出；关闭则常驻显示",
                HookMain.KEY_PEEK, 1);
        addSwitch(root, "屏蔽小天才下拉", "彻底禁用自带下拉控制中心，改用系统控制中心",
                HookMain.KEY_BLOCK_XTC, 1);
        addSwitch(root, "桌面原生下拉", "在桌面上拉直接唤出系统控制中心，并隐藏注入的状态栏",
                HookMain.KEY_LAUNCHER_NATIVE, 1);

        addSection(root, "手势与导航");
        addSwitch(root, "三键导航", "开启=底部三键导航；关闭=手势导航（三键模式下会禁用返回手势与手势条）",
                HookMain.KEY_NAV_MODE, 0);
        root.addView(buildNavHeightCard());
        root.addView(buildHintWidthCard());
        addSwitch(root, "显示导航提示线", "关闭后底部手势提示线不再显示（不影响手势操作）",
                HookMain.KEY_HINT_SHOW, 1);
        addInfo(root, "导航栏隐藏由 systemplus 负责",
                "本模块不再处理导航栏窗口。需要隐藏底部三键导航栏时，请在 systemplus 模块设置中开启对应开关。");

        addSection(root, "返回");
        addSwitch(root, "左侧返回手势", "从屏幕左边缘右滑显示返回箭头，松手返回；关闭则恢复原来的滑动关闭",
                HookMain.KEY_BACK_GESTURE, 1);
        root.addView(buildBackWidthCard());
        addSwitch(root, "返回键修复", "开启：用系统按键注入执行返回（更底层）；关闭：用应用广播模拟返回",
                HookMain.KEY_BACK_FIX, 1);

        addSection(root, "桌面");
        addSwitch(root, "隐藏其他桌面页面", "开启后只保留联系人 / 表盘 / 应用，其余页面全部隐藏",
                HookMain.KEY_HIDE_OTHER_PAGES, 0);
        addSwitch(root, "桌面透壁纸", "桌面其他页（联系人/应用）背景透明，直接显示系统壁纸（切换后需重启桌面生效）", 
                HookMain.KEY_PAGE_TRANSPARENT, 1);
        addSwitch(root, "联系人页使用系统通讯录", "桌面联系人页直接显示系统通讯录（添加联系人也写入系统通讯录）",
                HookMain.KEY_SYSTEM_CONTACTS, 1);
        addSwitch(root, "全局伪装已登录", "让桌面以为账号已登录/已绑定（无法登录 XTC 账号时使用）",
                HookMain.KEY_FAKE_LOGIN, 0);
        addSwitch(root, "显示表盘文字", "关闭后桌面不再绘制时间/日期/电量（排查卡死时可关）",
                HookMain.KEY_FACE_SHOW, 1);
        addSwitch(root, "禁用 IM 推送服务", "关闭 PushService/InnerService，切断开机 ANR 链路（会失去手机消息推送）",
                HookMain.KEY_DISABLE_PUSH, 1);
        addSwitch(root, "开机看门狗", "桌面进程卡死(stopped)时自动重启桌面，恢复触控",
                HookMain.KEY_BOOT_WATCHDOG, 1);
        root.addView(buildFaceColorCard());

        addSection(root, "控制中心");
        root.addView(buildCycleCard("组件上下间距", "上下间距",
                "点击切换：控制中心里组件之间的上下间距（默认 30%，100% 为原始间距）",
                HookMain.KEY_GAP_PERCENT, new int[]{100, 70, 50, 40, 30, 20, 0}, 30));
        root.addView(buildCycleCard("开关行高", "行高",
                "点击切换：两排开关之间的行高（默认 80%，越小两排图标越靠近）",
                HookMain.KEY_ROW_PERCENT, new int[]{100, 90, 80, 70, 60, 50}, 80));
        TextView footer = new TextView(this);
        footer.setText("更多功能开发中…\nv3.1 · 修改即时生效，无需重启");
        footer.setTextColor(SUB);
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        footer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.setMargins(0, dp(20), 0, 0);
        root.addView(footer, footLp);

        setContentView(scroll);
    }

    /** 表盘文字颜色选择 */
    private LinearLayout buildFaceColorCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText("表盘文字颜色");
        title.setTextColor(TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        card.addView(title);

        TextView desc = new TextView(this);
        desc.setText("点击色块立即生效");
        desc.setTextColor(SUB);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        card.addView(desc);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final int[] colors = {0xFF0078D7, 0xFFFFFFFF, 0xFF000000,
                0xFFFFEB3B, 0xFF4CAF50, 0xFFFF9800, 0xFFE91E63};
        for (final int col : colors) {
            View v = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(26), dp(26));
            lp.setMargins(dp(4), dp(8), dp(4), 0);
            v.setLayoutParams(lp);
            v.setBackgroundColor(col);
            v.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    Settings.Global.putInt(getContentResolver(),
                            HookMain.KEY_FACE_COLOR, col);
                    Toast.makeText(MainActivity.this, "已应用", Toast.LENGTH_SHORT).show();
                }
            });
            row.addView(v);
        }
        card.addView(row);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(clp);
        return card;
    }
    /** 顶条高度滑块: 8~16px */
    private LinearLayout buildTriggerCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        final TextView nameTv = new TextView(this);
        nameTv.setTextColor(TEXT);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        nameTv.setSingleLine(true);
        card.addView(nameTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView descTv = new TextView(this);
        descTv.setText("拖动调节顶条(触发条)高度，范围 8~16px");
        descTv.setTextColor(SUB);
        descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dp(6), 0, 0);
        card.addView(descTv, descLp);

        final int[] current = {Settings.Global.getInt(
                getContentResolver(), HookMain.KEY_TRIGGER_HEIGHT, 8)};
        current[0] = Math.max(8, Math.min(16, current[0]));
        nameTv.setText("顶条高度 " + current[0] + "px");

        SeekBar sb = new SeekBar(this);
        sb.setMax(8); // 8 + 0..8 = 8..16
        sb.setProgress(current[0] - 8);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 8 + progress;
                nameTv.setText("顶条高度 " + v + "px");
                if (fromUser) {
                    current[0] = v;
                    saveInt(HookMain.KEY_TRIGGER_HEIGHT, v);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        sbLp.setMargins(0, dp(8), 0, 0);
        card.addView(sb, sbLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardLp);
        return card;
    }

    /** 返回手势触摸条宽度滑块: 4~16px */
    private LinearLayout buildBackWidthCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        final TextView nameTv = new TextView(this);
        nameTv.setTextColor(TEXT);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        nameTv.setSingleLine(true);
        card.addView(nameTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView descTv = new TextView(this);
        descTv.setText("左边缘返回手势的触摸条宽度，范围 4~16px（越宽越容易触发）");
        descTv.setTextColor(SUB);
        descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dp(6), 0, 0);
        card.addView(descTv, descLp);

        final int[] current = {Settings.Global.getInt(
                getContentResolver(), HookMain.KEY_BACK_WIDTH, 12)};
        current[0] = Math.max(4, Math.min(16, current[0]));
        nameTv.setText("手势宽度 " + current[0] + "px");

        SeekBar sb = new SeekBar(this);
        sb.setMax(12); // 4 + 0..12 = 4..16
        sb.setProgress(current[0] - 4);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 4 + progress;
                nameTv.setText("手势宽度 " + v + "px");
                if (fromUser) {
                    current[0] = v;
                    saveInt(HookMain.KEY_BACK_WIDTH, v);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        sbLp.setMargins(0, dp(8), 0, 0);
        card.addView(sb, sbLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardLp);
        return card;
    }

    /** 底部手势条高度滑块: 12~24px */
    private LinearLayout buildNavHeightCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        final TextView nameTv = new TextView(this);
        nameTv.setTextColor(TEXT);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        nameTv.setSingleLine(true);
        card.addView(nameTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView descTv = new TextView(this);
        descTv.setText("底部手势条高度，范围 12~24px（越小越不容易误触）");
        descTv.setTextColor(SUB);
        descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dp(6), 0, 0);
        card.addView(descTv, descLp);

        final int[] current = {Settings.Global.getInt(
                getContentResolver(), HookMain.KEY_NAV_HEIGHT, 20)};
        current[0] = Math.max(12, Math.min(24, current[0]));
        nameTv.setText("手势条高度 " + current[0] + "px");

        SeekBar sb = new SeekBar(this);
        sb.setMax(12); // 12 + 0..12 = 12..24
        sb.setProgress(current[0] - 12);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 12 + progress;
                nameTv.setText("手势条高度 " + v + "px");
                if (fromUser) {
                    current[0] = v;
                    saveInt(HookMain.KEY_NAV_HEIGHT, v);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        sbLp.setMargins(0, dp(8), 0, 0);
        card.addView(sb, sbLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardLp);
        return card;
    }

    /** 底部手势提示条长度滑块: 48~200px */
    private LinearLayout buildHintWidthCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        final TextView nameTv = new TextView(this);
        nameTv.setTextColor(TEXT);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        nameTv.setSingleLine(true);
        card.addView(nameTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView descTv = new TextView(this);
        descTv.setText("手势导航底部提示条长度，占屏幕宽度的 40%~80%");
        descTv.setTextColor(SUB);
        descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dp(6), 0, 0);
        card.addView(descTv, descLp);

        final int[] current = {Settings.Global.getInt(
                getContentResolver(), HookMain.KEY_HINT_WIDTH, 60)};
        current[0] = Math.max(40, Math.min(80, current[0]));
        nameTv.setText("提示条长度 " + current[0] + "%");

        SeekBar sb = new SeekBar(this);
        sb.setMax(40); // 40 + 0..40 = 40..80
        sb.setProgress(current[0] - 40);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int v = 40 + progress;
                nameTv.setText("提示条长度 " + v + "%");
                if (fromUser) {
                    current[0] = v;
                    saveInt(HookMain.KEY_HINT_WIDTH, v);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        sbLp.setMargins(0, dp(8), 0, 0);
        card.addView(sb, sbLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardLp);
        return card;
    }

    /** 分组标题 */
    private void addSection(LinearLayout root, String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(SUB);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), dp(18), 0, dp(6));
        root.addView(tv, lp);
    }

    /** 提示卡片 */
    private void addInfo(LinearLayout root, String title, String desc) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        card.addView(tv);

        TextView dv = new TextView(this);
        dv.setText(desc);
        dv.setTextColor(SUB);
        dv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, dp(6), 0, 0);
        card.addView(dv, dlp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(10));
        root.addView(card, lp);
    }
    /** 通用开关卡片 */
    private void addSwitch(LinearLayout root, String title, String desc,
                           final String key, int def) {
        root.addView(buildSwitchCard(title, desc,
                Settings.Global.getInt(getContentResolver(), key, def) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(key, on ? 1 : 0);
                    }
                }));
    }
    /** 百分比循环卡片: 点击在 values 之间循环, 写入 Settings.Global */
    private LinearLayout buildCycleCard(String title, String unit, String desc,
                                        final String key, final int[] values, int def) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        final TextView nameTv = new TextView(this);
        nameTv.setTextColor(TEXT);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        nameTv.setSingleLine(true);
        card.addView(nameTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView descTv = new TextView(this);
        descTv.setText(desc);
        descTv.setTextColor(SUB);
        descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dp(6), 0, 0);
        card.addView(descTv, descLp);

        final int[] current = {Settings.Global.getInt(getContentResolver(), key, def)};
        nameTv.setText(title + " " + current[0] + "%");

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = values[0];
                for (int i = 0; i < values.length; i++) {
                    if (values[i] == current[0]) {
                        next = values[(i + 1) % values.length];
                        break;
                    }
                }
                current[0] = next;
                saveInt(key, next);
                nameTv.setText(title + " " + next + "%");
            }
        });

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardLp);
        return card;
    }

    private LinearLayout buildSwitchCard(String name, String desc, boolean checked,
                                         CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(CARD);
        int p = dp(12);
        card.setPadding(p, p, p, p);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(name);
        nameTv.setTextColor(TEXT);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        nameTv.setSingleLine(true);
        row.addView(nameTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        tintSwitch(sw, checked);
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton btn, boolean on) {
                tintSwitch(sw, on);
                listener.onCheckedChanged(btn, on);
            }
        });
        row.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView descTv = new TextView(this);
        descTv.setText(desc);
        descTv.setTextColor(SUB);
        descTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dp(6), 0, 0);
        card.addView(descTv, descLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(cardLp);
        return card;
    }

    private void tintSwitch(Switch sw, boolean on) {
        try {
            sw.getThumbDrawable().setTint(on ? ACCENT : 0xFF616161);
            sw.getTrackDrawable().setTint(on ? 0x804FC3F7 : 0xFF424242);
        } catch (Throwable ignored) {
        }
    }

    private void saveInt(String key, int value) {
        try {
            Settings.Global.putInt(getContentResolver(), key, value);
        } catch (Throwable t) {
            Toast.makeText(this, "保存失败：缺少 WRITE_SECURE_SETTINGS 权限", Toast.LENGTH_LONG).show();
        }
    }
}
