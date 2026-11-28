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

        // 功能卡片: 下滑唤出状态栏
        root.addView(buildSwitchCard(
                "下滑唤出",
                "状态栏默认隐藏，从顶部下滑唤出；关闭则常驻显示",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_PEEK, 1) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_PEEK, on ? 1 : 0);
                    }
                }));

        // 功能卡片: 屏蔽小天才下拉控制中心
        root.addView(buildSwitchCard(
                "屏蔽小天才下拉",
                "彻底禁用自带下拉控制中心，改用系统控制中心",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_BLOCK_XTC, 1) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_BLOCK_XTC, on ? 1 : 0);
                    }
                }));

        // 功能卡片: 桌面用原生下拉唤出系统控制中心
        root.addView(buildSwitchCard(
                "桌面原生下拉",
                "开启后在桌面下拉直接唤出系统控制中心，并隐藏注入的状态栏",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_LAUNCHER_NATIVE, 1) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_LAUNCHER_NATIVE, on ? 1 : 0);
                    }
                }));


        // 功能卡片: 左侧返回手势
        root.addView(buildSwitchCard(
                "左侧返回手势",
                "从屏幕左边缘右滑显示返回箭头，松手直接返回；关闭则恢复原来的滑动关闭",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_BACK_GESTURE, 1) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_BACK_GESTURE, on ? 1 : 0);
                    }
                }));

        // 功能卡片: 返回手势触摸条宽度(4~16px)
        root.addView(buildBackWidthCard());

        // 功能卡片: 返回键修复
        root.addView(buildSwitchCard(
                "返回键修复",
                "开启：用系统按键注入执行返回（更底层）；关闭：用应用广播模拟返回",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_BACK_FIX, 1) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_BACK_FIX, on ? 1 : 0);
                    }
                }));

        // 功能卡片: 导航方式(手势 / 三键)
        root.addView(buildSwitchCard(
                "三键导航",
                "开启=底部三键导航（返回/主页/最近任务），关闭=手势导航；三键模式下会禁用返回手势和手势条",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_NAV_MODE, 0) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_NAV_MODE, on ? 1 : 0);
                    }
                }));

        // 功能卡片: 底部手势条高度(12~24px)
        root.addView(buildNavHeightCard());

        // 功能卡片: 底部提示条长度(48~200px)
        root.addView(buildHintWidthCard());

        // 功能卡片: 显示导航提示线
        root.addView(buildSwitchCard(
                "显示导航提示线",
                "关闭后底部手势提示线不再显示（不影响手势操作）",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_HINT_SHOW, 1) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_HINT_SHOW, on ? 1 : 0);
                    }
                }));

        // 功能卡片: 移除桌面小组件/消息页
        root.addView(buildSwitchCard(
                "精简桌面页面",
                "开启后桌面只保留：联系人 / 表盘 / 应用（移除消息页、个人中心、动态插件页）",
                Settings.Global.getInt(getContentResolver(), HookMain.KEY_REMOVE_LAUNCHER_PAGES, 0) == 1,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean on) {
                        saveInt(HookMain.KEY_REMOVE_LAUNCHER_PAGES, on ? 1 : 0);
                    }
                }));

        // 功能卡片: 组件上下间距
        root.addView(buildCycleCard("组件上下间距", "上下间距", 
                "点击切换：控制中心里组件之间的上下间距（默认 30%，100% 为原始间距）",
                HookMain.KEY_GAP_PERCENT, new int[]{100, 70, 50, 40, 30, 20, 0}, 30));

        // 功能卡片: 开关两排行高
        root.addView(buildCycleCard("开关行高", "行高",
                "点击切换：两排开关之间的行高（默认 80%，越小两排图标越靠近）",
                HookMain.KEY_ROW_PERCENT, new int[]{100, 90, 80, 70, 60, 50}, 80));

        TextView footer = new TextView(this);
        footer.setText("更多功能开发中…\nv3.0 · 修改即时生效，无需重启");
        footer.setTextColor(SUB);
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        footer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.setMargins(0, dp(20), 0, 0);
        root.addView(footer, footLp);

        setContentView(scroll);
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
