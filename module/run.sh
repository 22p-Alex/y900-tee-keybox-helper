#!/system/bin/sh
MODDIR=${0%/*}
umask 077
exec timeout 180 env CLASSPATH="$MODDIR/classes.dex" app_process /system/bin local.teehelper.Updater "$MODDIR/config.json" "$@"
