#!/usr/bin/env bash
# Rebuilds the bundled companion executables for Android with 16 KB page
# alignment (required on Android 15+ devices with 16 KB memory pages).
#
#   librg.so         ripgrep 15.2.0  (PCRE2, Android NDK / bionic)
#   libgit.so        Git 2.56.0      (mbedTLS + curl, Android NDK / bionic)
#   libgitremote.so  git-remote-http 2.56.0
#
# The 2.4.0 companions used 4 KB (or misaligned RELRO) program headers, and
# Zig/musl static builds cannot be used either: musl's mallocng brk allocator
# assumes 4 KB pages on a 16 KB kernel (alloc_meta() mmaps a 4 KB PROT_NONE
# guard that the kernel rounds up to 16 KB, covering the heap it is about to
# use) and crashes before main. Every companion is therefore rebuilt against
# Android's bionic libc with the NDK r27 toolchain, targeting the app's
# minSdk 26, with
#   -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,relro -Wl,-z,now
# and verified with script/check-elf-16k.py.
#
# Run on Linux (the android-companions workflow runs it on ubuntu-latest):
#   ANDROID_NDK_LLVM_BIN=/path/to/ndk/.../bin bash script/build-companions-16k.sh [abi ...]
# Requirements: rustup + rustc 1.97.1 with the aarch64-linux-android and
# x86_64-linux-android targets, NDK r27, GNU make, CMake >= 3.22, curl, tar,
# sha256sum, bun (for the final Git staging step that re-verifies every pin).
#
# ABI arguments default to both "arm64-v8a" and "x86_64". Set SKIP_RG=1 or
# SKIP_GIT=1 to rebuild only one component (handy for iterating).
set -euo pipefail

ANDROID_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JNI="$ANDROID_DIR/app/src/main/jniLibs"
CACHE="$ANDROID_DIR/.cache/companions-16k"
GIT_CACHE="$ANDROID_DIR/.cache/git-build"

ANDROID_API=26
PAGE_LD_FLAGS=(-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,relro -Wl,-z,now)
CARGO_LD_FLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384 -C link-arg=-Wl,-z,relro -C link-arg=-Wl,-z,now"

RG_VERSION=15.2.0
RG_SOURCE_SHA256=7605249d3eb0d5f170e3414498e3344e26b1e7a147aec518b57090b80036a562
GIT_VERSION=2.56.0
ZLIB_VERSION=1.3.2
CURL_VERSION=8.23.0
MBEDTLS_VERSION=3.6.7

# Hash pins match script/build-git-android.ts (kernel.org sha256sums.asc,
# zlib/curl/mbedtls release tarballs, curl.se CA bundle).
GIT_SHA256=26c56c296b38c0695b26fa95f475f1d01704d2d38e73465ca30b0b2f5dc789d3
ZLIB_SHA256=d7a0654783a4da529d1bb793b7ad9c3318020af77667bcae35f95d0e42a792f3
CURL_SHA256=8dadd7d2536a314f982ad05a651b713f426bf7d02cc2c76cffb9796f2218e6c5
MBEDTLS_SHA256=a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6

if [[ -z "${ANDROID_NDK_LLVM_BIN:-}" ]]; then
  for candidate in "${ANDROID_HOME:-}"/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin \
                   "${ANDROID_SDK_ROOT:-}"/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin \
                   "$HOME"/Android/Sdk/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin; do
    if [[ -x "$candidate/llvm-strip" ]]; then ANDROID_NDK_LLVM_BIN="$candidate"; break; fi
  done
fi
LLVM="${ANDROID_NDK_LLVM_BIN:-}"
for tool in llvm-ar llvm-ranlib llvm-strip; do
  if [[ ! -x "$LLVM/$tool" ]]; then
    echo "missing $tool under ANDROID_NDK_LLVM_BIN (${LLVM:-unset})" >&2
    exit 1
  fi
done
NDK_ROOT="$(cd "$LLVM/../../../../.." && pwd)"
NDK_CMAKE="$NDK_ROOT/build/cmake/android.toolchain.cmake"
if [[ ! -f "$NDK_CMAKE" ]]; then
  echo "missing NDK CMake toolchain file at $NDK_CMAKE" >&2
  exit 1
fi

# $1 = Android clang triple prefix (aarch64-linux-android | x86_64-linux-android)
ndk_cc() {
  local cc="$LLVM/$1$ANDROID_API-clang"
  if [[ ! -x "$cc" ]]; then
    echo "missing NDK clang wrapper $cc" >&2
    exit 1
  fi
  printf '%s\n' "$cc"
}

abis=("$@")
if [[ ${#abis[@]} -eq 0 ]]; then abis=(arm64-v8a x86_64); fi

fetch_verified() {
  local url="$1" dest="$2" sha="$3"
  if [[ -f "$dest" ]] && echo "$sha  $dest" | sha256sum -c --status -; then return 0; fi
  mkdir -p "$(dirname "$dest")"
  echo "fetching $url"
  curl -fsSL --retry 5 --retry-delay 2 -o "$dest.part" "$url"
  echo "$sha  $dest.part" | sha256sum -c -
  mv "$dest.part" "$dest"
}

# --- ripgrep -----------------------------------------------------------------
if [[ "${SKIP_RG:-0}" != "1" ]]; then
  mkdir -p "$CACHE"
  RG_TAR="$CACHE/ripgrep-$RG_VERSION.tar.gz"
  fetch_verified \
    "https://github.com/BurntSushi/ripgrep/archive/refs/tags/$RG_VERSION.tar.gz" \
    "$RG_TAR" "$RG_SOURCE_SHA256"
  RG_SRC="$CACHE/ripgrep-$RG_VERSION"
  [[ -d "$RG_SRC" ]] || tar -xzf "$RG_TAR" -C "$CACHE"

  build_rg() {
    local abi="$1" triple="$2"
    local cc
    cc="$(ndk_cc "$triple")"
    local key="${triple//-/_}"
    local upper="${triple^^}"
    upper="${upper//-/_}"
    echo "== ripgrep $RG_VERSION $abi ($triple, NDK bionic API $ANDROID_API) =="
    (
      cd "$RG_SRC"
      env \
        "CC_$key=$cc" \
        "AR_$key=$LLVM/llvm-ar" \
        "RANLIB_$key=$LLVM/llvm-ranlib" \
        "CARGO_TARGET_${upper}_LINKER=$cc" \
        "CARGO_TARGET_${upper}_RUSTFLAGS=$CARGO_LD_FLAGS" \
        cargo build --locked --profile release-lto --features pcre2 --target "$triple" --bin rg
    )
    mkdir -p "$JNI/$abi"
    "$LLVM/llvm-strip" --strip-all "$RG_SRC/target/$triple/release-lto/rg" -o "$JNI/$abi/librg.so"
  }

  for abi in "${abis[@]}"; do
    case "$abi" in
      arm64-v8a) build_rg "$abi" aarch64-linux-android ;;
      x86_64) build_rg "$abi" x86_64-linux-android ;;
      *) echo "unknown ABI: $abi" >&2; exit 2 ;;
    esac
  done
fi

# --- Git ---------------------------------------------------------------------
if [[ "${SKIP_GIT:-0}" != "1" ]]; then
  mkdir -p "$GIT_CACHE/downloads" "$GIT_CACHE/srcs" "$GIT_CACHE/out"
  fetch_verified "https://www.kernel.org/pub/software/scm/git/git-$GIT_VERSION.tar.xz" \
    "$GIT_CACHE/downloads/git-$GIT_VERSION.tar.xz" "$GIT_SHA256"
  fetch_verified "https://github.com/madler/zlib/releases/download/v$ZLIB_VERSION/zlib-$ZLIB_VERSION.tar.xz" \
    "$GIT_CACHE/downloads/zlib-$ZLIB_VERSION.tar.xz" "$ZLIB_SHA256"
  fetch_verified "https://curl.se/download/curl-$CURL_VERSION.tar.xz" \
    "$GIT_CACHE/downloads/curl-$CURL_VERSION.tar.xz" "$CURL_SHA256"
  fetch_verified "https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-$MBEDTLS_VERSION/mbedtls-$MBEDTLS_VERSION.tar.bz2" \
    "$GIT_CACHE/downloads/mbedtls-$MBEDTLS_VERSION.tar.bz2" "$MBEDTLS_SHA256"
  # The CA bundle is checked out from the repository's LF-normalized blob,
  # which already matches the pin verified by build-git-android.ts.
  cp "$ANDROID_DIR/app/src/main/assets/cacert.pem" "$GIT_CACHE/downloads/cacert.pem"

  for tarball in "$GIT_CACHE"/downloads/*.tar.*; do
    name="$(basename "$tarball")"
    dir="$GIT_CACHE/srcs/${name%.tar.*}"
    [[ -d "$dir" ]] || tar -xf "$tarball" -C "$GIT_CACHE/srcs"
  done
  ls -d "$GIT_CACHE/srcs"/* >/dev/null

  build_git() {
    local abi="$1" arch="$2" ndk_triple="$3"
    local build="$CACHE/build/git-$arch"
    local sysroot="$GIT_CACHE/sysroot-$arch"
    local cc
    cc="$(ndk_cc "$ndk_triple")"
    rm -rf "$build" "$sysroot"
    mkdir -p "$build" "$sysroot/lib" "$sysroot/include" "$GIT_CACHE/out/$arch"

    local zlib="$GIT_CACHE/srcs/zlib-$ZLIB_VERSION"
    local mbed="$GIT_CACHE/srcs/mbedtls-$MBEDTLS_VERSION"
    local curl_src="$GIT_CACHE/srcs/curl-$CURL_VERSION"
    local git_src="$GIT_CACHE/srcs/git-$GIT_VERSION"

    # Bionic has no pthread cancellation (pthread_setcancelstate is absent).
    # Git's atfork guard in run-command.c calls it unconditionally when
    # pthreads are enabled; report success, since there is nothing to cancel.
    local compat="$GIT_CACHE/shims/bionic-compat.h"
    mkdir -p "$(dirname "$compat")"
    cat > "$compat" <<'EOF'
#ifndef PTHREAD_CANCEL_DISABLE
#define PTHREAD_CANCEL_DISABLE 0
#endif
#ifndef PTHREAD_CANCEL_ENABLE
#define PTHREAD_CANCEL_ENABLE 0
#endif
#define pthread_setcancelstate(state, oldstate) 0
EOF

    echo "== git deps $abi: zlib $ZLIB_VERSION =="
    mkdir -p "$build/zlib"
    local c obj
    for c in "$zlib"/*.c; do
      obj="$build/zlib/$(basename "${c%.c}").o"
      "$cc" -O2 -fPIC -DZ_HAVE_UNISTD_H -c "$c" -o "$obj"
    done
    "$LLVM/llvm-ar" rcs "$sysroot/lib/libz.a" "$build"/zlib/*.o
    install -m 644 "$zlib/zlib.h" "$zlib/zconf.h" "$sysroot/include/"

    echo "== git deps $abi: mbedTLS $MBEDTLS_VERSION =="
    cmake -S "$mbed" -B "$build/mbedtls" \
      -DCMAKE_TOOLCHAIN_FILE="$NDK_CMAKE" \
      -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$ANDROID_API" \
      -DCMAKE_BUILD_TYPE=Release \
      -DENABLE_PROGRAMS=OFF -DENABLE_TESTING=OFF \
      -DUSE_SHARED_MBEDTLS_LIBRARY=OFF -DUSE_STATIC_MBEDTLS_LIBRARY=ON \
      -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DCMAKE_INSTALL_PREFIX="$sysroot"
    cmake --build "$build/mbedtls" --parallel "$(nproc)"
    cmake --install "$build/mbedtls"
    ls -l "$sysroot/lib/libmbedtls.a" "$sysroot/lib/libmbedx509.a" "$sysroot/lib/libmbedcrypto.a"

    echo "== git deps $abi: curl $CURL_VERSION =="
    cmake -S "$curl_src" -B "$build/curl" \
      -DCMAKE_TOOLCHAIN_FILE="$NDK_CMAKE" \
      -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$ANDROID_API" \
      -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$sysroot" \
      -DBUILD_SHARED_LIBS=OFF -DBUILD_CURL_EXE=OFF -DBUILD_TESTING=OFF \
      -DCURL_USE_MBEDTLS=ON \
      -DMBEDTLS_INCLUDE_DIR="$sysroot/include" \
      -DMBEDTLS_LIBRARY="$sysroot/lib/libmbedtls.a" \
      -DMBEDX509_LIBRARY="$sysroot/lib/libmbedx509.a" \
      -DMBEDCRYPTO_LIBRARY="$sysroot/lib/libmbedcrypto.a" \
      -DCURL_ZLIB=ON -DZLIB_INCLUDE_DIR="$sysroot/include" -DZLIB_LIBRARY="$sysroot/lib/libz.a" \
      -DUSE_LIBIDN2=OFF -DCURL_USE_LIBPSL=OFF -DCURL_USE_LIBSSH2=OFF \
      -DUSE_NGHTTP2=OFF -DCURL_DISABLE_LDAP=ON -DCURL_DISABLE_LDAPS=ON -DCURL_USE_GSSAPI=OFF \
      -DCURL_BROTLI=OFF -DCURL_ZSTD=OFF
    cmake --build "$build/curl" --parallel "$(nproc)"
    cmake --install "$build/curl"
    ls -l "$sysroot/lib/libcurl.a"

    echo "== git $GIT_VERSION $abi =="
    make -C "$git_src" clean >/dev/null 2>&1 || true
    cat > "$git_src/config.mak" <<EOF
CC = $cc
AR = $LLVM/llvm-ar
RANLIB = $LLVM/llvm-ranlib
CFLAGS = -O2 -fPIC -I$sysroot/include -include $compat
LDFLAGS = -L$sysroot/lib ${PAGE_LD_FLAGS[*]}
NO_GETTEXT = YesPlease
NO_TCLTK = YesPlease
NO_PERL = YesPlease
NO_PYTHON = YesPlease
NO_EXPAT = YesPlease
NO_ICONV = YesPlease
NO_OPENSSL = YesPlease
NO_REGEX = NeedsStartEnd
NO_RUST = YesPlease
NO_CROSS_DIRECTORY_HARDLINKS = YesPlease
NO_INSTALL_HARDLINKS = YesPlease
CURLDIR = $sysroot
CURL_LDFLAGS = -lcurl
ZLIB_PATH = $sysroot
# Bionic only exposes getrandom(2) from API 28 and minSdk is 26; Git's
# Linux default (CSPRNG_METHOD = getrandom from config.mak.uname) does not
# link, so use wrapper.c's /dev/urandom CSPRNG fallback.
CSPRNG_METHOD = /dev/urandom
# Bionic folds pthreads into libc; there is no libpthread to link.
PTHREAD_LIBS =
EXTLIBS += -lmbedtls -lmbedx509 -lmbedcrypto
EOF
    make -C "$git_src" -j"$(nproc)" git git-remote-http
    cp "$git_src/git" "$GIT_CACHE/out/$arch/git"
    cp "$git_src/git-remote-http" "$GIT_CACHE/out/$arch/git-remote-http"
  }

  for abi in "${abis[@]}"; do
    case "$abi" in
      arm64-v8a) build_git "$abi" aarch64 aarch64-linux-android ;;
      x86_64) build_git "$abi" x86_64 x86_64-linux-android ;;
      *) echo "unknown ABI: $abi" >&2; exit 2 ;;
    esac
  done

  # Stage through the repository script so every pin (including cacert.pem)
  # and ELF machine check is re-verified before the binaries land in jniLibs.
  for abi in "${abis[@]}"; do
    bun run "$ANDROID_DIR/script/build-git-android.ts" --abi="$abi"
  done
fi

echo "== verifying 16 KB ELF compliance =="
files=()
for abi in "${abis[@]}"; do
  for name in librg.so libgit.so libgitremote.so; do
    [[ -f "$JNI/$abi/$name" ]] && files+=("$JNI/$abi/$name")
  done
done
python3 "$ANDROID_DIR/script/check-elf-16k.py" "${files[@]}"
echo "companions 16 KB build complete"
