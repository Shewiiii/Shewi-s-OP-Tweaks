#!/system/bin/sh

[ "$BOOTMODE" = true ] || abort "Install this module from the Magisk app"
[ "$API" -ge 35 ] || abort "Android Material You requires Android 15 or newer"

ui_print "Open Android Material You after restarting"
ui_print "Grant root to the editor in Magisk before applying colors"
