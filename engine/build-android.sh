#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -n "${ANDROID_SDK_ROOT:-}" && -d "$ANDROID_SDK_ROOT/ndk" ]]; then
    ANDROID_NDK_HOME="$(ls -d "$ANDROID_SDK_ROOT"/ndk/* | sort -V | tail -n 1)"
  elif [[ -n "${ANDROID_HOME:-}" && -d "$ANDROID_HOME/ndk" ]]; then
    ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -n 1)"
  else
    echo "ANDROID_NDK_HOME is not set and could not be auto-detected" >&2
    exit 1
  fi
fi

NDK_BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ ! -d "$NDK_BIN" ]]; then
  echo "NDK bin directory not found: $NDK_BIN" >&2
  exit 1
fi

export AR_aarch64_linux_android="$NDK_BIN/llvm-ar"
export RANLIB_aarch64_linux_android="$NDK_BIN/llvm-ranlib"
export AR_armv7_linux_androideabi="$NDK_BIN/llvm-ar"
export RANLIB_armv7_linux_androideabi="$NDK_BIN/llvm-ranlib"
export AR_x86_64_linux_android="$NDK_BIN/llvm-ar"
export RANLIB_x86_64_linux_android="$NDK_BIN/llvm-ranlib"

export CC_aarch64_linux_android="$NDK_BIN/aarch64-linux-android26-clang"
export CXX_aarch64_linux_android="$NDK_BIN/aarch64-linux-android26-clang++"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK_BIN/aarch64-linux-android26-clang"

export CC_armv7_linux_androideabi="$NDK_BIN/armv7a-linux-androideabi26-clang"
export CXX_armv7_linux_androideabi="$NDK_BIN/armv7a-linux-androideabi26-clang++"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$NDK_BIN/armv7a-linux-androideabi26-clang"

export CC_x86_64_linux_android="$NDK_BIN/x86_64-linux-android26-clang"
export CXX_x86_64_linux_android="$NDK_BIN/x86_64-linux-android26-clang++"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$NDK_BIN/x86_64-linux-android26-clang"

ABIS="${WHATSYAP_RUST_ABIS:-arm64-v8a}"
TARGET_DIR="${CARGO_TARGET_DIR:-$SCRIPT_DIR/target}"

for ABI in $ABIS; do
  case "$ABI" in
    arm64-v8a)
      TARGET="aarch64-linux-android"
      ;;
    armeabi-v7a)
      TARGET="armv7-linux-androideabi"
      ;;
    x86_64)
      TARGET="x86_64-linux-android"
      ;;
    *)
      echo "Unsupported ABI in WHATSYAP_RUST_ABIS: $ABI" >&2
      exit 1
      ;;
  esac

  if [[ "$ABI" == "arm64-v8a" || "$ABI" == "x86_64" ]]; then
    (cd "$SCRIPT_DIR" && cargo rustc --release --lib --locked --target "$TARGET" --target-dir "$TARGET_DIR" "$@" -- \
      -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384)
  else
    (cd "$SCRIPT_DIR" && cargo rustc --release --lib --locked --target "$TARGET" --target-dir "$TARGET_DIR" "$@")
  fi

  JNI_DIR="$REPO_ROOT/app/src/main/jniLibs/$ABI"
  mkdir -p "$JNI_DIR"
  "$NDK_BIN/llvm-strip" --strip-unneeded -o "$JNI_DIR/libwhatsyap_web.so" "$TARGET_DIR/$TARGET/release/libwhatsyap_web.so"

  if [[ "$ABI" == "arm64-v8a" || "$ABI" == "x86_64" ]]; then
    if [[ -x "$NDK_BIN/llvm-objdump" ]]; then
      ALIGNS="$("$NDK_BIN/llvm-objdump" -p "$JNI_DIR/libwhatsyap_web.so" | awk '/LOAD/ && /align 2\*\*/ { sub(/.*align 2\*\*/, ""); print $1 }')"
      if [[ -z "$ALIGNS" ]]; then
        echo "ERROR: Could not read ELF LOAD alignment for $JNI_DIR/libwhatsyap_web.so" >&2
        exit 1
      fi
      for pow in $ALIGNS; do
        if (( pow < 14 )); then
          echo "ERROR: $JNI_DIR/libwhatsyap_web.so has LOAD segment align 2**$pow (< 16 KB)" >&2
          exit 1
        fi
      done
    fi
  fi
  ls -lh "$JNI_DIR/libwhatsyap_web.so"
done
