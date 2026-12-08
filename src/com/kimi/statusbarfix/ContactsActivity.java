package com.kimi.statusbarfix;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * AOSP 风格通讯录: 列表 / 详情 / 编辑 / 删除。
 * 添加与编辑均直接写入系统 ContactsContract。
 */
public class ContactsActivity extends Activity {

    private static final int BG = 0xFF121212;
    private static final int CARD = 0xFF1E1E1E;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int SUB = 0xFF9E9E9E;
    private static final int ACCENT = 0xFF4285F4;
    private static final int DANGER = 0xFFE53935;
    private static final int REQ_PERM = 1001;

    private FrameLayout container;
    private int screen = 0; // 0=list 1=detail 2=editor

    private String curName;
    private String curNumber;
    private boolean editingNew;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setBackgroundDrawableResource(android.R.color.black);
        container = new FrameLayout(this);
        container.setBackgroundColor(BG);
        setContentView(container);
        if (!hasPerm()) {
            requestPermissions(new String[]{
                    android.Manifest.permission.READ_CONTACTS,
                    android.Manifest.permission.WRITE_CONTACTS}, REQ_PERM);
        } else {
            showList();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        showList();
    }

    private boolean hasPerm() {
        return checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(android.Manifest.permission.WRITE_CONTACTS)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onBackPressed() {
        if (screen == 0) {
            super.onBackPressed();
        } else {
            showList();
        }
    }

    /* ---------------- 列表 ---------------- */

    private void showList() {
        screen = 0;
        container.removeAllViews();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // 标题栏
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(10), dp(10), dp(10));
        TextView title = text("联系人", 18, TEXT, true);
        bar.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView add = text("+", 24, ACCENT, true);
        add.setGravity(Gravity.CENTER);
        add.setPadding(dp(10), 0, dp(10), 0);
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editingNew = true;
                curName = "";
                curNumber = "";
                showEditor();
            }
        });
        bar.addView(add);
        root.addView(bar);

        // 列表
        List<String[]> list = listContacts();
        ScrollView sv = new ScrollView(this);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        sv.addView(rows);
        if (list.isEmpty()) {
            TextView empty = text("暂无联系人", 14, SUB, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(80), 0, 0);
            rows.addView(empty);
        } else {
            for (final String[] c : list) {
                rows.addView(buildRow(c[0], c[1]));
            }
        }
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        container.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private View buildRow(final String name, final String number) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(CARD);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                curName = name;
                curNumber = number;
                showDetail();
            }
        });

        row.addView(avatar(name), new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, 0, 0);
        col.addView(text(name, 15, TEXT, false));
        col.addView(text(number, 12, SUB, false));
        row.addView(col, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(2));
        row.setLayoutParams(lp);
        return row;
    }

    private View avatar(String name) {
        TextView tv = new TextView(this);
        String ch = (name != null && name.length() > 0)
                ? name.substring(0, 1).toUpperCase() : "?";
        tv.setText(ch);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(colorFor(name));
        tv.setBackground(bg);
        return tv;
    }

    private int colorFor(String s) {
        int h = 0;
        if (s != null) for (int i = 0; i < s.length(); i++) h = h * 31 + s.charAt(i);
        int[] colors = {0xFF4285F4, 0xFF34A853, 0xFFFBBC05, 0xFFEA4335,
                0xFF9C27B0, 0xFF00BCD4, 0xFFFF5722};
        return colors[Math.abs(h) % colors.length];
    }

    /* ---------------- 详情 ---------------- */

    private void showDetail() {
        screen = 1;
        container.removeAllViews();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(10));

        FrameLayout av = new FrameLayout(this);
        View a = avatar(curName);
        av.addView(a, new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER));
        root.addView(av, new LinearLayout.LayoutParams(dp(64), dp(64)));

        TextView name = text(curName, 20, TEXT, true);
        name.setPadding(0, dp(6), 0, 0);
        root.addView(name);
        TextView num = text(curNumber, 13, SUB, false);
        num.setPadding(0, dp(4), 0, 0);
        root.addView(num);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER);
        btns.setPadding(0, dp(12), 0, 0);
        btns.addView(btn("拨号", ACCENT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_DIAL,
                            Uri.parse("tel:" + curNumber)));
                } catch (Throwable ignored) {
                }
            }
        }), btnLp());
        btns.addView(btn("编辑", 0xFF3A3A3A, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editingNew = false;
                showEditor();
            }
        }), btnLp());
        btns.addView(btn("删除", DANGER, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDelete();
            }
        }), btnLp());
        root.addView(btns);
        ScrollView dsv = new ScrollView(this);
        dsv.addView(root);
        container.addView(dsv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setMessage("删除联系人 " + curName + " ?")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        deleteContact(curNumber);
                        showList();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ---------------- 编辑/新增 ---------------- */

    private void showEditor() {
        screen = 2;
        container.removeAllViews();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(6), dp(10), dp(6));

        root.addView(text(editingNew ? "新建联系人" : "编辑联系人", 15, TEXT, true));
        root.addView(text("姓名", 12, SUB, false));
        final EditText nameEt = edit(curName);
        root.addView(nameEt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(text("电话", 12, SUB, false));
        final EditText numEt = edit(curNumber);
        numEt.setInputType(InputType.TYPE_CLASS_PHONE);
        root.addView(numEt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(8), 0, 0);
        btns.addView(btn("取消", 0xFF3A3A3A, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editingNew) showList(); else showDetail();
            }
        }), btnLp());
        btns.addView(btn("保存", ACCENT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String n = nameEt.getText().toString().trim();
                String p = numEt.getText().toString().trim();
                if (p.length() == 0) {
                    Toast.makeText(ContactsActivity.this, "请填写电话", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (editingNew) {
                    insertContact(n.length() > 0 ? n : p, p);
                } else {
                    updateContact(curNumber, n.length() > 0 ? n : p, p);
                }
                showList();
            }
        }), btnLp());
        root.addView(btns);
        ScrollView esv = new ScrollView(this);
        esv.addView(root);
        container.addView(esv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /* ---------------- 数据 ---------------- */

    private List<String[]> listContacts() {
        List<String[]> out = new ArrayList<String[]>();
        Cursor cur = null;
        try {
            ContentResolver cr = getContentResolver();
            cur = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER},
                    null, null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            if (cur != null) {
                while (cur.moveToNext()) {
                    String name = cur.getString(0);
                    String num = cur.getString(1);
                    if (num == null) continue;
                    if (!seen.add(num.replace(" ", ""))) continue;
                    out.add(new String[]{name != null ? name : num, num});
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return out;
    }

    private void insertContact(String name, String number) {
        try {
            ArrayList<ContentProviderOperation> ops = new ArrayList<ContentProviderOperation>();
            ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build());
            ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                    .build());
            ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE,
                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build());
            getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
            notifyLauncher();
        } catch (Throwable t) {
            Toast.makeText(this, "添加失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateContact(String oldNumber, String name, String number) {
        try {
            ContentResolver cr = getContentResolver();
            Cursor cur = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone._ID,
                            ContactsContract.CommonDataKinds.Phone.RAW_CONTACT_ID,
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID},
                    ContactsContract.CommonDataKinds.Phone.NUMBER + "=?",
                    new String[]{oldNumber}, null);
            if (cur == null) return;
            long rawId = -1;
            long dataId = -1;
            try {
                if (cur.moveToNext()) {
                    dataId = cur.getLong(0);
                    rawId = cur.getLong(1);
                }
            } finally {
                cur.close();
            }
            if (rawId < 0) return;
            ArrayList<ContentProviderOperation> ops = new ArrayList<ContentProviderOperation>();
            ops.add(ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                    .withSelection(ContactsContract.Data._ID + "=?",
                            new String[]{String.valueOf(dataId)})
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                    .build());
            Cursor nc = cr.query(ContactsContract.Data.CONTENT_URI,
                    new String[]{ContactsContract.Data._ID},
                    ContactsContract.Data.RAW_CONTACT_ID + "=? AND "
                            + ContactsContract.Data.MIMETYPE + "=?",
                    new String[]{String.valueOf(rawId),
                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE},
                    null);
            if (nc != null) {
                try {
                    if (nc.moveToNext()) {
                        ops.add(ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                                .withSelection(ContactsContract.Data._ID + "=?",
                                        new String[]{String.valueOf(nc.getLong(0))})
                                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                                .build());
                    }
                } finally {
                    nc.close();
                }
            }
            cr.applyBatch(ContactsContract.AUTHORITY, ops);
            notifyLauncher();
        } catch (Throwable t) {
            Toast.makeText(this, "保存失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void deleteContact(String number) {
        try {
            ContentResolver cr = getContentResolver();
            Cursor cur = cr.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.RAW_CONTACT_ID},
                    ContactsContract.CommonDataKinds.Phone.NUMBER + "=?",
                    new String[]{number}, null);
            if (cur == null) return;
            ArrayList<Long> ids = new ArrayList<Long>();
            try {
                while (cur.moveToNext()) ids.add(cur.getLong(0));
            } finally {
                cur.close();
            }
            for (Long id : ids) {
                cr.delete(ContactsContract.RawContacts.CONTENT_URI,
                        ContactsContract.RawContacts._ID + "=?",
                        new String[]{String.valueOf(id)});
            }
            notifyLauncher();
        } catch (Throwable t) {
            Toast.makeText(this, "删除失败", Toast.LENGTH_SHORT).show();
        }
    }

    /* ---------------- UI 工具 ---------------- */

    private void notifyLauncher() {
        try {
            Intent i = new Intent("com.kimi.statusbarfix.REFRESH_CONTACTS");
            i.setPackage("com.xtc.i3launcher");
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) tv.getPaint().setFakeBoldText(true);
        return tv;
    }

    private EditText edit(String s) {
        EditText et = new EditText(this);
        et.setText(s);
        et.setTextColor(TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        et.setSingleLine(true);
        et.setBackgroundColor(0xFF262626);
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(6));
        et.setLayoutParams(lp);
        return et;
    }

    private Button btn(String s, int bg, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(bg);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams btnLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(84), dp(38));
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }
}
