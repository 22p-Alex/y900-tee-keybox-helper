#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
TOOLCHAIN=${TEE_TOOLCHAIN:-/Users/22p/Documents/ChatGPT/Andriod-pen/repairs/2026-11-16_y900/pen_event_v2/toolchain}
mkdir -p "$ROOT/build/classes" "$ROOT/build/dex"
javac -source 8 -target 8 -encoding UTF-8 -classpath "$TOOLCHAIN/android-35.jar" -d "$ROOT/build/classes" "$ROOT/src/local/teehelper/Updater.java"
jar cf "$ROOT/build/classes.jar" -C "$ROOT/build/classes" .
java -cp "$TOOLCHAIN/d8-35.jar" com.android.tools.r8.D8 --min-api 26 --lib "$TOOLCHAIN/android-35.jar" --output "$ROOT/build/dex" "$ROOT/build/classes.jar"
shasum -a 256 "$ROOT/src/local/teehelper/Updater.java" | cut -d ' ' -f 1 > "$ROOT/build/source-sha256.txt"
shasum -a 256 "$ROOT/build/dex/classes.dex" | cut -d ' ' -f 1 > "$ROOT/build/dex-sha256.txt"
