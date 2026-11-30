#!/system/bin/sh

MODDIR=${0%/*}
if [ "$(/system/bin/getprop sys.boot_completed)" = 1 ]; then
    export CLASSPATH="$MODDIR/system/app/AndroidMaterialYou/AndroidMaterialYou.apk"
    /system/bin/app_process /system/bin dev.androidmaterialyou.PaletteCommand restore || exit 1
fi

rm -f /data/adb/android-material-you/state.json
