#!/system/bin/sh
MODDIR=${0%/*}
"$MODDIR/run.sh" check
"$MODDIR/run.sh" status
