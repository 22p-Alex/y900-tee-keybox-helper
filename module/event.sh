#!/system/bin/sh
MODDIR=${0%/*}
[ -e "$MODDIR/disable" ] && exit 0
case "$3" in
  *[Kk][Ee][Yy][Bb][Oo][Xx]*.[Xx][Mm][Ll])
    "$MODDIR/run.sh" scan >/dev/null 2>&1 ;;
esac
