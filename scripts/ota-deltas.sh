#!/usr/bin/env bash
# Дельты OTA: от последних версий к новой, чтобы телефон качал мегабайты, а не ~160 МБ.
#
#   scripts/ota-deltas.sh <канал> <новый.apk> <новый versionCode> [номера прогонов release через запятую]
#
# В релизе канала хранятся базы — полные APK прошлых версий «OMNIX-<канал>.<код>.apk»
# (последние KEEP штук) — и дельты «OMNIX-<канал>.<код>-to-<новый>.apkdelta» только к новой версии.
# Приложение просит дельту от своей версии; нет её — качает полный APK, как раньше.
# Любая ошибка здесь не валит релиз: без дельт обновление просто будет полным.
set -uo pipefail

CHANNEL="$1"
NEW_APK="$2"
NEW_CODE="$3"
EXTRA_RUNS="${4:-}"
KEEP=5
WORK="$(mktemp -d)"
PREFIX="OMNIX-${CHANNEL}"

if ! gh release view "$CHANNEL" >/dev/null 2>&1; then
  echo "delta: релиза $CHANNEL ещё нет — дельты не нужны"
  exit 0
fi

assets() { gh release view "$CHANNEL" --json assets --jq '.assets[].name'; }

base_codes() {
  assets | sed -n "s/^${PREFIX}\.\([0-9][0-9]*\)\.apk$/\1/p" | sort -n | uniq
}

upload_base() { # код файл
  cp "$2" "$WORK/${PREFIX}.$1.apk"
  gh release upload "$CHANNEL" "$WORK/${PREFIX}.$1.apk" --clobber
}

# 1. Текущий полный APK релиза (предыдущая версия) — тоже база, если её ещё нет.
PREV_CODE="$(gh release view "$CHANNEL" --json body --jq .body | sed -n 's/^versionCode=\([0-9][0-9]*\).*/\1/p' | head -n1)"
if [ -n "$PREV_CODE" ] && [ "$PREV_CODE" != "$NEW_CODE" ] && ! base_codes | grep -qx "$PREV_CODE"; then
  if gh release download "$CHANNEL" -p "${PREFIX}.apk" -O "$WORK/prev.apk"; then
    upload_base "$PREV_CODE" "$WORK/prev.apk" || echo "::warning::не удалось сохранить базу $PREV_CODE"
  fi
fi

# 2. Явно заказанные старые версии: APK из артефактов прогонов release с этими номерами.
IFS=',' read -r -a RUNS <<< "$EXTRA_RUNS"
for n in "${RUNS[@]}"; do
  n="$(echo "$n" | tr -dc '0-9')"
  [ -n "$n" ] || continue
  base_codes | grep -qx "$n" && continue
  id="$(gh run list --workflow release.yml --limit 200 --json databaseId,number \
        --jq ".[] | select(.number == $n) | .databaseId" | head -n1)"
  [ -n "$id" ] || { echo "::warning::прогон release №$n не найден"; continue; }
  mkdir -p "$WORK/run-$n"
  gh run download "$id" -D "$WORK/run-$n" || { echo "::warning::артефакт прогона №$n недоступен"; continue; }
  apk="$(find "$WORK/run-$n" -name "*${CHANNEL}*release*.apk" | head -n1)"
  [ -n "$apk" ] || apk="$(find "$WORK/run-$n" -name '*release*.apk' | head -n1)"
  [ -n "$apk" ] && upload_base "$n" "$apk" || echo "::warning::в прогоне №$n нет APK"
done

# 3. Новая версия — база для следующих дельт.
upload_base "$NEW_CODE" "$NEW_APK" || echo "::warning::не удалось сохранить базу $NEW_CODE"

# 4. Лишние базы и устаревшие дельты — прочь.
mapfile -t CODES < <(base_codes)
COUNT=${#CODES[@]}
for ((i = 0; i < COUNT - KEEP; i++)); do
  gh release delete-asset "$CHANNEL" "${PREFIX}.${CODES[$i]}.apk" -y || true
done
assets | grep -E "^${PREFIX}\.[0-9]+-to-[0-9]+\.apkdelta$" | grep -v -- "-to-${NEW_CODE}\.apkdelta$" \
  | while read -r old; do gh release delete-asset "$CHANNEL" "$old" -y || true; done

# 5. Дельты от каждой оставшейся базы к новой версии.
for code in $(base_codes); do
  [ "$code" = "$NEW_CODE" ] && continue
  base="$WORK/base-$code.apk"
  gh release download "$CHANNEL" -p "${PREFIX}.${code}.apk" -O "$base" || continue
  out="$WORK/${PREFIX}.${code}-to-${NEW_CODE}.apkdelta"
  if python3 scripts/apkdelta.py make "$base" "$NEW_APK" "$out"; then
    gh release upload "$CHANNEL" "$out" --clobber || echo "::warning::не удалось выложить дельту $code"
  else
    echo "::warning::дельта $code → $NEW_CODE не собралась"
  fi
done

rm -rf "$WORK"
exit 0
