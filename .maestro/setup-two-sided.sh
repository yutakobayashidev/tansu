#!/usr/bin/env bash
# two-sided.yaml の前提を用意する。架空の両面の名刺（表 front.jpg・裏 back.jpg）を置く。
# 表は「検証 花子 / 株式会社見本システムズ」、裏は「Hanako Kensho / Mihon Systems Inc.」（値はすべて架空）。
# 使い方: .maestro/setup-two-sided.sh SERIAL
set -euo pipefail
serial=${1:?usage: setup-two-sided.sh SERIAL}
here=$(cd "$(dirname "$0")" && pwd)
# 開発用 AVD の既定画面（320x640 mdpi）では画像詳細の表と裏が収まらないため、一般的なスマホの大きさにする。
# 戻すには: adb -s SERIAL shell wm size reset && adb -s SERIAL shell wm density reset
adb -s "$serial" shell wm size 1080x2340
adb -s "$serial" shell wm density 440
dir=/sdcard/Pictures/yosuga-two-sided
adb -s "$serial" shell rm -rf "$dir"
adb -s "$serial" shell mkdir -p "$dir"
adb -s "$serial" push "$here"/fixtures/two-sided/*.jpg "$dir"/ >/dev/null
adb -s "$serial" shell touch -m -d 2026-01-01T10:00:00 "$dir/front.jpg"
adb -s "$serial" shell touch -m -d 2026-01-01T10:00:01 "$dir/back.jpg"
