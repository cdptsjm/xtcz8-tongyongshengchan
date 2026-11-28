#!/system/bin/sh
# Z8 StatusBarFix Magisk module

MODDIR=${0%/*}

until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 2; done
sleep 3

# 1) 停止 xtcpartitionverify 的空二进制无限重启(否则 init 常驻 20%+ CPU)
setprop ctl.stop xtcpartitionverify

# 2) Chrome 命令行参数(缩放/跳过首次启动)
if [ -f "$MODDIR/tools/chrome-command-line" ]; then
    cp -f "$MODDIR/tools/chrome-command-line" /data/local/chrome-command-line
    chmod 644 /data/local/chrome-command-line
fi
# 伪装已绑定(与模块设置联动)
if [ "$(settings get global z8sbf_fake_login)" = "1" ]; then
    setprop persist.sys.bindstatus true
fi