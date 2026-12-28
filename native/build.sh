#!/bin/sh
# Rebuilds app/src/main/jniLibs/*/libcohere.so. Only needed after changing cohere.c or the transcribe.cpp version.
# Usage: build.sh <unpacked transcribe_cpp_native-0.6.0.tar.gz from PyPI> <Android NDK 28> [host]
# Needs cmake and ninja. "host" builds for this computer instead, for TranscriberTest.
set -e
here=$(cd "$(dirname "$0")" && pwd)
work=${TMPDIR:-/tmp}/cohere-build
build() { # name, then cmake options
    name=$1; shift
    cmake -S "$here" -B "$work/$name" -G Ninja -DCMAKE_BUILD_TYPE=Release -DTRANSCRIBE_SOURCE="$source" "$@"
    cmake --build "$work/$name" --target cohere
}
source=$(cd "$1" && pwd); ndk=$2
if [ "$3" = host ]; then build host; echo "$work/host/libcohere.so"; exit; fi
android() { # ABI, then cmake options
    abi=$1; shift
    build "$abi" -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" \
        -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DGGML_NATIVE=OFF "$@"
    mkdir -p "$here/../app/src/main/jniLibs/$abi"
    "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip -o "$here/../app/src/main/jniLibs/$abi/libcohere.so" "$work/$abi/libcohere.so"
}
# The dot product and half precision instructions make it several times faster. Phones have had them since about 2018.
android arm64-v8a -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16
