#!/system/bin/sh
MODDIR=${0%/*}
BB=/data/adb/ksu/bin/busybox
# Android mksh marks redirected extra descriptors close-on-exec; BusyBox ash
# keeps fd 9 available to flock and its lock held by this service process.
if [ "${TEE_HELPER_BUSYBOX_SHELL:-0}" != 1 ]; then
  export TEE_HELPER_BUSYBOX_SHELL=1
  exec "$BB" sh "$0"
fi
umask 077
while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 15; done
[ -e "$MODDIR/disable" ] && exit 0
mkdir -p /data/adb/teesim-keybox-helper
chmod 0700 /data/adb/teesim-keybox-helper
# Hold an OS lock for the service lifetime. A second manual start exits quietly.
exec 9>/data/adb/teesim-keybox-helper/service.lock
"$BB" flock -n 9 || exit 0
# timeout ends the blocking file watcher every six hours so that the same
# service can check expiry. No timer subshell or resident Java process.
INTERVAL=$("$BB" sed -n 's/.*"checkIntervalSeconds": *\([0-9][0-9]*\).*/\1/p' "$MODDIR/config.json")
case "$INTERVAL" in ''|*[!0-9]*) INTERVAL=21600 ;; esac
[ "$INTERVAL" -ge 3600 ] && [ "$INTERVAL" -le 86400 ] || INTERVAL=21600
while [ ! -e "$MODDIR/disable" ]; do
  "$MODDIR/run.sh" check >/dev/null 2>&1
  if [ -d /data/media/0/Download ]; then
    timeout "$INTERVAL" "$BB" inotifyd "$MODDIR/event.sh" /data/media/0/Download:wy
  else
    sleep 60
  fi
done
