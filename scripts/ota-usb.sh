#!/usr/bin/env bash
# Обновить OMNIX на телефоне по USB дельтой: скачать мегабайты вместо ~160 МБ.
#
#   scripts/ota-usb.sh [канал]   (по умолчанию staging)
#
# Нужны: adb (телефон с включённой отладкой по USB), curl, python3.
# Берёт установленный APK с телефона, качает дельту от его версии к последней
# из релиза канала, собирает новый APK (SHA-256 проверяется) и ставит поверх.
set -euo pipefail

CHANNEL="${1:-staging}"
PKG="com.omnix.assistant.${CHANNEL}"
[ "$CHANNEL" = "prod" ] && PKG="com.omnix.assistant"
REPO="1sgender/omnix"
ADB="${ADB:-adb}"
PY="${PYTHON:-python3}"
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

CURRENT="$("$ADB" shell dumpsys package "$PKG" | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -n1)"
[ -n "$CURRENT" ] || { echo "на телефоне нет $PKG"; exit 1; }
LATEST="$(curl -fsSL "https://api.github.com/repos/$REPO/releases/tags/$CHANNEL" \
  | "$PY" -c 'import json,re,sys; print(re.search(r"versionCode=(\d+)", json.load(sys.stdin)["body"]).group(1))')"
echo "на телефоне $CURRENT, последняя $LATEST"
[ "$LATEST" -gt "$CURRENT" ] || { echo "обновлять нечего"; exit 0; }

DELTA_URL="https://github.com/$REPO/releases/download/$CHANNEL/OMNIX-$CHANNEL.$CURRENT-to-$LATEST.apkdelta"
"$ADB" pull "$("$ADB" shell pm path "$PKG" | sed -n 's/^package://p' | head -n1 | tr -d '\r')" "$WORK/old.apk" >/dev/null
if curl -fL --retry 5 -C - -o "$WORK/p.apkdelta" "$DELTA_URL"; then
  "$PY" "$HERE/apkdelta.py" apply "$WORK/old.apk" "$WORK/p.apkdelta" "$WORK/new.apk"
else
  echo "дельты от $CURRENT нет — качаю полный APK"
  curl -fL --retry 5 -C - -o "$WORK/new.apk" "https://github.com/$REPO/releases/download/$CHANNEL/OMNIX-$CHANNEL.apk"
fi
"$ADB" install -r "$WORK/new.apk"
echo "готово: $LATEST"
