#!/system/bin/sh
set -eu
MODDIR=${0%/*}
INBOX=/data/adb/teesim-keybox-helper/ui-inbox
umask 077
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 1
case "${1:-}" in
  begin)
    mkdir -p "$INBOX"
    chmod 0700 "$INBOX"
    /data/adb/ksu/bin/busybox find "$INBOX" -type f -name 'import.*' -mmin +60 -delete
    UPLOAD=$(mktemp "$INBOX/import.XXXXXXXXXXXX")
    chmod 0600 "$UPLOAD"
    printf '%s\n' "${UPLOAD##*/}"
    exit 0 ;;
  append|import|discard) ;;
  *) exit 1 ;;
esac
TOKEN=${2:-}
case "$TOKEN" in import.*) ;; *) exit 1 ;; esac
SUFFIX=${TOKEN#import.}
case "$SUFFIX" in ''|*[!A-Za-z0-9]*) exit 1 ;; esac
[ "${#SUFFIX}" -ge 6 ] && [ "${#SUFFIX}" -le 32 ] || exit 1
UPLOAD=$INBOX/$TOKEN
[ -f "$UPLOAD" ] && [ ! -L "$UPLOAD" ] || exit 1
case "$1" in
  append)
    DATA=${3:-}
    case "$DATA" in ''|*[!A-Za-z0-9+/=]*) exit 1 ;; esac
    [ "${#DATA}" -le 32768 ] || exit 1
    printf '%s' "$DATA" | /data/adb/ksu/bin/busybox base64 -d >> "$UPLOAD"
    [ "$(wc -c < "$UPLOAD")" -le 1048576 ] || { rm -f "$UPLOAD"; exit 1; } ;;
  import)
    trap 'rm -f "$UPLOAD"' EXIT
    "$MODDIR/run.sh" import-selected "$UPLOAD" ;;
  discard) rm -f "$UPLOAD" ;;
esac
