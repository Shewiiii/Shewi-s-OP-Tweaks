#!/system/bin/sh

MODDIR=${0%/*}
[ -f /data/adb/android-material-you/state.json ] || exit 0

attempt=0
while [ "$(/system/bin/getprop sys.boot_completed)" != 1 ]; do
    [ "$attempt" -lt 60 ] || exit 1
    attempt=$((attempt + 1))
    sleep 2
done

export CLASSPATH="$MODDIR/system/app/AndroidMaterialYou/AndroidMaterialYou.apk"
if ! /system/bin/app_process /system/bin dev.androidmaterialyou.PaletteCommand boot; then
    sleep 3
    /system/bin/app_process /system/bin dev.androidmaterialyou.PaletteCommand boot
fi
