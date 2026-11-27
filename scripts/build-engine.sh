#!/usr/bin/env bash
# Rebuilds libtinyasr_jni.so for every shipped ABI.
#
# The .so files are committed (app/src/main/jniLibs/<abi>), so a normal APK
# build needs no NDK and no Rust. Run this only when the JNI bridge
# (app/src/main/cpp/tinyasr_jni.c) or the engine (third_party/tinyasr) changes.
#
# Needs: rustup (stable), the Android NDK, and curl.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
src="$root/third_party/tinyasr"
jni="$root/app/src/main/cpp/tinyasr_jni.c"
ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/android-sdk}/ndk/27.0.12077973}"
api=23

# ABI -> Rust target, clang triple
abis=(
  "arm64-v8a:aarch64-linux-android:aarch64-linux-android"
  "x86_64:x86_64-linux-android:x86_64-linux-android"
)

for entry in "${abis[@]}"; do
  IFS=: read -r abi rusttarget triple <<<"$entry"
  echo "== $abi ($rusttarget)"

  rustup target add "$rusttarget" >/dev/null
  cargo build --manifest-path "$src/Cargo.toml" --release --features c-api \
      --target "$rusttarget" >/dev/null

  mkdir -p "$root/app/src/main/cpp/prebuilt/$abi"
  cp "$src/target/$rusttarget/release/libtinyasr.a" \
     "$root/app/src/main/cpp/prebuilt/$abi/libtinyasr.a"

  toolbin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
  cc="$toolbin/${triple}${api}-clang"

  mkdir -p "$root/app/src/main/jniLibs/$abi"
  "$cc" -shared -fPIC -O2 -Wall -Wextra \
      -I"$src/include" \
      -o "$root/app/src/main/jniLibs/$abi/libtinyasr_jni.so" \
      "$jni" \
      "$root/app/src/main/cpp/prebuilt/$abi/libtinyasr.a" \
      -llog -ldl -lm \
      -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--exclude-libs,ALL \
      -Wl,--no-undefined

  "$toolbin/llvm-strip" --strip-unneeded \
      "$root/app/src/main/jniLibs/$abi/libtinyasr_jni.so"
done

echo "done:"
ls -l "$root"/app/src/main/jniLibs/*/libtinyasr_jni.so
