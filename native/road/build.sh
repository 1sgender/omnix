#!/usr/bin/env bash
# Собирает свой путь OMNIX к серверу: модуль VPN из YaJarvis (MIT, закреплённая версия) и наш мост к нему.
#
#   build.sh android <папка> <abi>...   библиотека для телефона: <папка>/<abi>/libomnix_road.so
#   build.sh check <папка>              программа для проверки серверов с этого компьютера
#   build.sh test                       тесты модуля и моста
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
work=${OMNIX_ROAD_WORK:-$here/../../build/road}
revision=959714b9197883666dda356b9ff87492fabb8e3e # 0.11.7

absolute() { mkdir -p "$1" && (cd "$1" && pwd); }

work=$(absolute "$work")
source=$work/yajarvis
if [ "$(git -C "$source" rev-parse HEAD 2>/dev/null || true)" != "$revision" ]; then
  rm -rf "$source"
  git init -q "$source"
  git -C "$source" config core.autocrlf false
  git -C "$source" remote add origin https://github.com/newfpv/YaJarvis
  for attempt in 1 2 3 4; do
    git -C "$source" fetch -q --depth 1 origin "$revision" && break
    [ "$attempt" = 4 ] && exit 1
    sleep $((attempt * 5))
  done
fi
# Каждый раз с чистого листа: правки ниже ложатся на нетронутый модуль.
git -C "$source" checkout -q --force "$revision"
module=$source/jarvis/modules/vpn
# Сам модуль знает TCP, WebSocket и XHTTP поверх TLS. Настоящие серверы чаще держат XHTTP и gRPC за REALITY.
git -C "$source" apply "$here/transports.patch"
cp "$here/grpc.rs" "$module/src/grpc.rs"
cp "$here/transports.rs" "$module/src/tests/transports.rs"
mkdir -p "$module/examples"
cp "$here/road.rs" "$module/src/road.rs"
cp "$here/check.rs" "$module/examples/check.rs"
printf '\n#[allow(non_snake_case)]\npub mod road;\n' >> "$module/src/lib.rs"

# На машинах GitHub Rust бывает старше, чем нужно модулю.
[ -z "${CI:-}" ] || rustup update stable

export CARGO_TARGET_DIR=$work/target
# В YaJarvis сбой останавливает программу целиком. Здесь это приложение человека, поэтому сбой остаётся внутри.
export CARGO_PROFILE_RELEASE_PANIC=unwind

case ${1:-} in
  android)
    out=$(absolute "$2")
    shift 2
    cd "$source/jarvis"
    ndk=${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}
    [ -d "$ndk" ] || ndk=$(ls -d "${ANDROID_HOME:?нужен Android SDK}"/ndk/* | sort -V | tail -1)
    tools=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
    for abi in "$@"; do
      case $abi in
        arm64-v8a) target=aarch64-linux-android clang=aarch64-linux-android29-clang ;;
        armeabi-v7a) target=armv7-linux-androideabi clang=armv7a-linux-androideabi29-clang ;;
        x86_64) target=x86_64-linux-android clang=x86_64-linux-android29-clang ;;
        *) echo "неизвестная архитектура $abi" >&2; exit 1 ;;
      esac
      rustup target add "$target"
      name=${target//-/_}
      export "CC_$name=$tools/$clang" "AR_$name=$tools/llvm-ar"
      export "CARGO_TARGET_${name^^}_LINKER=$tools/$clang"
      # Страницы памяти по 16 КБ: новые телефоны иначе библиотеку не загрузят.
      export "CARGO_TARGET_${name^^}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-soname,libomnix_road.so"
      cargo rustc --locked --release -p jarvis-vpn --lib --crate-type cdylib --target "$target"
      mkdir -p "$out/$abi"
      cp "$CARGO_TARGET_DIR/$target/release/libjarvis_vpn.so" "$out/$abi/libomnix_road.so"
    done
    ;;
  check)
    out=$(absolute "$2")
    cd "$source/jarvis"
    cargo build --locked --release -p jarvis-vpn --example check
    program=$CARGO_TARGET_DIR/release/examples/check
    [ -f "$program.exe" ] && program=$program.exe
    cp "$program" "$out/"
    ;;
  test)
    cd "$source/jarvis"
    cargo test --locked -p jarvis-vpn
    ;;
  *)
    sed -n '2,6p' "$0"
    exit 2
    ;;
esac
