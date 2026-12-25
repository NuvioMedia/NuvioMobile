#!/usr/bin/env bash
set -euo pipefail

# Match androidApp/build.gradle.kts. A runner may have an unpacked NDK that
# sdkmanager doesn't recognize as installed, so check the tools themselves.
ndk_version=29.0.14206865
cmake_version=3.22.1
ndk="$ANDROID_HOME/ndk/$ndk_version"
cmake_bin="$ANDROID_HOME/cmake/$cmake_version/bin"

packages=()
if [[ ! -f "$ndk/build/cmake/android.toolchain.cmake" || ! -x "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang++" ]]; then
  packages+=("ndk;$ndk_version")
fi
if [[ ! -x "$cmake_bin/cmake" || ! -x "$cmake_bin/ninja" ]]; then
  packages+=("cmake;$cmake_version")
fi

if (( ${#packages[@]} )); then
  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install "${packages[@]}"
fi
