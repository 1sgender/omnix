#!/usr/bin/env bash
# Офлайн-модели речи для релиза (17.12, решение владельца):
#  1. зеркало на GitHub (релиз «models»): из Туркменистана сервер OMNIX без VPN недоступен,
#     а GitHub открывается — приложение качает модели сначала отсюда;
#  2. туркменские модели (распознавание и голос) встраиваются в APK: assets/bundled-models.
#
#   scripts/offline-models.sh <папка assets>
#
# Нужен GH_TOKEN с правом contents: write. Размер и SHA-256 — те же, что в OfflineSpeechModels.kt.
set -euo pipefail
ASSETS="$1"
SERVER="https://omnix.144.31.14.236.sslip.io/models"
RELEASE="models"
WORK="$(mktemp -d)"
# имя  размер  sha256  встроить(1/0)
MODELS="
tk-voice 67528197 265b2e52d4c325dfb96664394ad8c308cf35e9728677172da0975098af10e270 1
tk-asr-whisper-v3 201610887 90ab86439d195b914b0302357f7be389e38d112b29e13ba85b0910f4049e1de3 1
ru-voice 68193351 708cfee0563b598e0c0d6fe427863c2f8ff27228b3da8bfa62dfc8be0fffce60 0
ru-asr-gigaam 159216698 b2aa0122501e9cc93d80f0f3e3e9eb32803d851fbf3c76ea2762033c0e6bb355 0
"

if ! gh release view "$RELEASE" >/dev/null 2>&1; then
  gh release create "$RELEASE" --prerelease --title "OMNIX offline models" \
    --notes "Офлайн-модели речи OMNIX (зеркало). Лицензии и атрибуция — NOTICE в репозитории."
fi
have="$(gh release view "$RELEASE" --json assets --jq '.assets[].name')"

check() { # файл размер sha
  [ "$(stat -c %s "$1")" = "$2" ] && [ "$(sha256sum "$1" | cut -d' ' -f1)" = "$3" ]
}

mkdir -p "$ASSETS/bundled-models"
echo "$MODELS" | while read -r name size sha bundle; do
  [ -n "$name" ] || continue
  zip="$WORK/$name.zip"
  if echo "$have" | grep -qx "$name.zip"; then
    gh release download "$RELEASE" -p "$name.zip" -O "$zip"
  else
    curl -fsSL --retry 3 -o "$zip" "$SERVER/$name.zip"
  fi
  if ! check "$zip" "$size" "$sha"; then
    echo "::error::$name.zip: размер или SHA-256 не совпали"
    exit 1
  fi
  if ! echo "$have" | grep -qx "$name.zip"; then
    gh release upload "$RELEASE" "$zip"
    echo "зеркало: $name.zip выложен"
  fi
  if [ "$bundle" = "1" ]; then
    cp "$zip" "$ASSETS/bundled-models/$name.zip"
    echo "встроено: $name.zip ($size байт)"
  fi
done
rm -rf "$WORK"
