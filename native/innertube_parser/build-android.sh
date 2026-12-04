#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
JNI_LIBS_DIR="${REPO_ROOT}/app/src/main/jniLibs"

export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-/home/abhishek/Android/Sdk/ndk/27.1.12297006}"
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"

cargo test --manifest-path "${SCRIPT_DIR}/Cargo.toml"

mkdir -p "${JNI_LIBS_DIR}"
cd "${SCRIPT_DIR}"
cargo ndk \
    --platform 26 \
    -t arm64-v8a \
    -t armeabi-v7a \
    -t x86_64 \
    -o "${JNI_LIBS_DIR}" \
    build --release
