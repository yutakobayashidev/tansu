#!/usr/bin/env bash
# demo.yaml の前提を用意する。README の画面写真に使う、架空の名刺画像 3 枚を置く。
# 使い方: .maestro/setup-demo.sh SERIAL
set -euo pipefail
serial=${1:?usage: setup-demo.sh SERIAL}
here=$(cd "$(dirname "$0")" && pwd)
# 一般的なスマホの大きさにする。
# 戻すには: adb -s SERIAL shell wm size reset && adb -s SERIAL shell wm density reset
adb -s "$serial" shell wm size 1080x2340
adb -s "$serial" shell wm density 440
dir=/sdcard/Pictures/yosuga-demo
adb -s "$serial" shell rm -rf "$dir"
adb -s "$serial" shell mkdir -p "$dir"
adb -s "$serial" push "$here"/fixtures/demo/*.jpg "$dir"/ >/dev/null
adb -s "$serial" shell touch -m -d 2026-01-01T10:00:00 "$dir/card-a.jpg"
adb -s "$serial" shell touch -m -d 2026-01-03T10:00:00 "$dir/card-b.jpg"
adb -s "$serial" shell touch -m -d 2026-01-05T10:00:00 "$dir/card-c.jpg"
# 時計・電波・電池の表示を固定する（demo mode）。
adb -s "$serial" shell settings put global sysui_demo_allowed 1
demo() { adb -s "$serial" shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
demo enter
demo clock -e hhmm 0900
demo battery -e level 100 -e plugged false
demo network -e wifi show -e level 4
demo notifications -e visible false
