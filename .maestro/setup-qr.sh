#!/usr/bin/env bash
# qr-overlay.yaml の前提を用意する。QR コード入りの架空の名刺画像 1 枚を置く。
# 画像の QR は次の vCard 3.0（値はすべて架空）:
#   FN:検証 花子 / N:検証;花子;;; / ORG:株式会社見本システムズ;開発部 / TITLE:主任
#   TEL;TYPE=work,voice:03-0000-0000 / TEL;TYPE=cell:090-0000-0000
#   EMAIL:hanako.kensho@example.com / URL:https://example.com/
# 使い方: .maestro/setup-qr.sh SERIAL
set -euo pipefail
serial=${1:?usage: setup-qr.sh SERIAL}
here=$(cd "$(dirname "$0")" && pwd)
# 開発用 AVD の既定画面（320x640 mdpi）では候補の項目が収まらないため、一般的なスマホの大きさにする。
# 戻すには: adb -s SERIAL shell wm size reset && adb -s SERIAL shell wm density reset
adb -s "$serial" shell wm size 1080x2340
adb -s "$serial" shell wm density 440
dir=/sdcard/Pictures/yosuga-qr
adb -s "$serial" shell rm -rf "$dir"
adb -s "$serial" shell mkdir -p "$dir"
adb -s "$serial" push "$here"/fixtures/qr/card-qr.jpg "$dir"/ >/dev/null
