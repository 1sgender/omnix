#!/usr/bin/env bash
# Офлайн-модели для релиза (17.12, решение владельца):
#  1. зеркало на GitHub (релиз «models»): из Туркменистана сервер OMNIX без VPN недоступен,
#     а GitHub открывается — приложение качает модели сначала отсюда;
#  2. модели речи (туркменские и русские) встраиваются в APK: assets/bundled-models.
#     Локальная языковая модель не встраивается: 1,5 ГБ — APK вышел бы за 2 ГБ, предел
#     файла в релизе GitHub; она только в зеркале.
#
#   scripts/offline-models.sh <папка assets>
#
# Нужен GH_TOKEN с правом contents: write. Размер и SHA-256 — те же, что в OfflineSpeechModels.kt
# и LocalAiModels.kt.
set -euo pipefail
ASSETS="$1"
SERVER="https://omnix.144.31.14.236.sslip.io/models"
HF="https://huggingface.co/litert-community"
RELEASE="models"
WORK="$(mktemp -d)"
# файл  размер  sha256  встроить(1/0)  источник
MODELS="
tk-voice.zip 67528197 265b2e52d4c325dfb96664394ad8c308cf35e9728677172da0975098af10e270 1 $SERVER/tk-voice.zip
tk-asr-whisper-v3.zip 201610887 90ab86439d195b914b0302357f7be389e38d112b29e13ba85b0910f4049e1de3 1 $SERVER/tk-asr-whisper-v3.zip
ru-voice.zip 68193351 708cfee0563b598e0c0d6fe427863c2f8ff27228b3da8bfa62dfc8be0fffce60 1 $SERVER/ru-voice.zip
ru-asr-gigaam.zip 159216698 b2aa0122501e9cc93d80f0f3e3e9eb32803d851fbf3c76ea2762033c0e6bb355 1 $SERVER/ru-asr-gigaam.zip
Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task 546660344 e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2 0 $HF/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task
Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task 1597913616 8d867a7c93a6acf2892f08e0174e2f6f351ad256b7e3cfb6d6cd9c89794b42e0 0 $HF/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task
"

if ! gh release view "$RELEASE" >/dev/null 2>&1; then
  gh release create "$RELEASE" --prerelease --title "OMNIX offline models" \
    --notes "Офлайн-модели OMNIX (зеркало). Лицензии и атрибуция — NOTICE в репозитории."
fi
have="$(gh release view "$RELEASE" --json assets --jq '.assets[].name')"

check() { # файл размер sha
  [ "$(stat -c %s "$1")" = "$2" ] && [ "$(sha256sum "$1" | cut -d' ' -f1)" = "$3" ]
}

mkdir -p "$ASSETS/bundled-models"
echo "$MODELS" | while read -r name size sha bundle source; do
  [ -n "$name" ] || continue
  mirrored=0
  echo "$have" | grep -qx "$name" && mirrored=1
  # Уже в зеркале и не встраивается — качать незачем.
  if [ "$mirrored" = "1" ] && { [ "$bundle" = "0" ] || [ "${BUNDLE_MODELS:-true}" != "true" ]; }; then
    echo "зеркало: $name уже есть"
    continue
  fi
  file="$WORK/$name"
  if [ "$mirrored" = "1" ]; then
    gh release download "$RELEASE" -p "$name" -O "$file"
  else
    curl -fsSL --retry 3 -o "$file" "$source"
  fi
  if ! check "$file" "$size" "$sha"; then
    echo "::error::$name: размер или SHA-256 не совпали"
    exit 1
  fi
  if [ "$mirrored" = "0" ]; then
    gh release upload "$RELEASE" "$file"
    echo "зеркало: $name выложен"
  fi
  if [ "$bundle" = "1" ] && [ "${BUNDLE_MODELS:-true}" = "true" ]; then
    mv "$file" "$ASSETS/bundled-models/$name"
    echo "встроено: $name ($size байт)"
  else
    rm -f "$file"
  fi
done
rm -rf "$WORK"
