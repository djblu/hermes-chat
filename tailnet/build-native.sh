#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
ndk="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
compiler="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
go mod download tailscale.com
mkdir -p ../build/native/assets/licenses
install -m 644 "$(go list -m -f '{{.Dir}}' tailscale.com)/LICENSE" ../build/native/assets/licenses/tailscale.txt
install -m 644 "$(go env GOROOT)/LICENSE" ../build/native/assets/licenses/go.txt

build() {
    local abi="$1" arch="$2" clang="$3"
    local output="../build/native/lib/$abi"
    mkdir -p "$output"
    CGO_ENABLED=1 GOOS=android GOARCH="$arch" CC="$compiler/$clang" \
        go build -trimpath -tags ts_omit_logtail -buildmode=c-shared -ldflags='-s -w' \
        -o "$output/libhermestailnet.so" .
}

build arm64-v8a arm64 aarch64-linux-android26-clang &
arm64=$!
build x86_64 amd64 x86_64-linux-android26-clang &
x86=$!
GOARM=7 build armeabi-v7a arm armv7a-linux-androideabi26-clang &
arm32=$!
wait "$arm64"
wait "$x86"
wait "$arm32"
