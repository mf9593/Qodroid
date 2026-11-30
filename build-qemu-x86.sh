#!/bin/bash
# Build QEMU x86_64 for Android arm64 in the container (no Docker needed)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JNILIBS="${SCRIPT_DIR}/app/src/main/jniLibs/arm64-v8a"
ASSETS="${SCRIPT_DIR}/app/src/main/assets"
WORK_DIR="/tmp/qemu-build"
PREFIX="/tmp/qemu-deps"

# NDK r27d (aarch64 host)
NDK="/root/buildenv/ndk/android-ndk-r27d"
LLVM="${NDK}/toolchains/llvm/prebuilt/linux-aarch64"
export CC="${LLVM}/bin/aarch64-linux-android26-clang"
export AR="${LLVM}/bin/llvm-ar"
export RANLIB="${LLVM}/bin/llvm-ranlib"
export PKG_CONFIG_LIBDIR="${PREFIX}/lib/pkgconfig"
export PKG_CONFIG_PATH=""

QEMU_VERSION=$(grep -E '^podroidQemuVersion=' "${SCRIPT_DIR}/gradle.properties" | cut -d= -f2)
QEMU_DIR="qemu-${QEMU_VERSION}"

# wget with timeout and retry
fetch() {
    local url="$1" dest="$2"
    if [ -f "$dest" ]; then log "Already downloaded: $(basename "$dest")"; return 0; fi
    log "Downloading $(basename "$dest")..."
    wget --timeout=30 --tries=3 -q "$url" -O "$dest" || error "Download failed: $url"
}

log() { printf "\033[1;34m==>\033[0m %s\n" "$*"; }
success() { printf "\033[1;32mSUCCESS:\033[0m %s\n" "$*"; }
error() { printf "\033[1;31mERROR:\033[0m %s\n" "$*"; exit 1; }

mkdir -p "${PREFIX}/lib" "${PREFIX}/include" "${PREFIX}/lib/pkgconfig"
mkdir -p "${WORK_DIR}"
cd "${WORK_DIR}"

# ── Cross-compilation config for meson ──
log "Creating meson cross-compilation config..."
cat > /tmp/cross-android-aarch64.ini << EOF
[binaries]
c = '${CC}'
cpp = '${LLVM}/bin/aarch64-linux-android26-clang++'
ar = '${AR}'
ranlib = '${RANLIB}'
strip = '${LLVM}/bin/llvm-strip'
pkg-config = 'pkg-config'

[host_machine]
system = 'linux'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'

[properties]
needs_exe_wrapper = true
EOF

# ── pkg-config wrapper ──
cat > "${LLVM}/bin/llvm-pkg-config" << EOF
#!/bin/sh
export PKG_CONFIG_LIBDIR=${PREFIX}/lib/pkgconfig
export PKG_CONFIG_PATH=
exec pkg-config "\$@"
EOF
chmod +x "${LLVM}/bin/llvm-pkg-config"

# ── pcre2 ──
if [ ! -f "${PREFIX}/lib/libpcre2-8.a" ]; then
    log "Building pcre2..."
    fetch "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-10.44/pcre2-10.44.tar.gz" "pcre2-10.44.tar.gz"
    [ -d pcre2-10.44 ] || tar xf pcre2-10.44.tar.gz
    cd pcre2-10.44
    ./configure --host=aarch64-linux-android --prefix="${PREFIX}" --enable-static --disable-shared CC="${CC}" > /dev/null 2>&1
    make -j$(nproc) > /dev/null 2>&1 && make install > /dev/null 2>&1
    cd ..
    success "pcre2"
else
    log "pcre2 already built"
fi

# ── libffi ──
if [ ! -f "${PREFIX}/lib/libffi.a" ]; then
    log "Building libffi..."
    fetch "https://github.com/libffi/libffi/releases/download/v3.4.6/libffi-3.4.6.tar.gz" "libffi-3.4.6.tar.gz"
    [ -d libffi-3.4.6 ] || tar xf libffi-3.4.6.tar.gz
    cd libffi-3.4.6
    ./configure --host=aarch64-linux-android --prefix="${PREFIX}" --enable-static --disable-shared CC="${CC}" > /dev/null 2>&1
    make -j$(nproc) > /dev/null 2>&1 && make install > /dev/null 2>&1
    cd ..
    success "libffi"
else
    log "libffi already built"
fi

# ── libiconv shim ──
if [ ! -f "${PREFIX}/lib/libiconv.a" ]; then
    log "Building libiconv shim..."
    cat > "${PREFIX}/include/iconv.h" << 'EOF'
#ifndef PODROID_ICONV_H
#define PODROID_ICONV_H
#include <stddef.h>
typedef void *iconv_t;
iconv_t iconv_open(const char *tocode, const char *fromcode);
size_t iconv(iconv_t cd, char **inbuf, size_t *inbytesleft, char **outbuf, size_t *outbytesleft);
int iconv_close(iconv_t cd);
#endif
EOF
    cat > /tmp/iconv_shim.c << 'EOF'
#include <errno.h>
#include <stddef.h>
#include <string.h>
#include <iconv.h>
iconv_t iconv_open(const char *tocode, const char *fromcode) {
    if (!tocode || !fromcode) { errno = EINVAL; return (iconv_t)-1; }
    return (iconv_t)1;
}
size_t iconv(iconv_t cd, char **inbuf, size_t *inbytesleft, char **outbuf, size_t *outbytesleft) {
    (void)cd;
    if (!inbuf || !inbytesleft || !outbuf || !outbytesleft) { errno = EINVAL; return (size_t)-1; }
    if (!*inbuf || *inbytesleft == 0) return 0;
    if (!*outbuf || *outbytesleft == 0) { errno = E2BIG; return (size_t)-1; }
    size_t n = (*inbytesleft < *outbytesleft) ? *inbytesleft : *outbytesleft;
    memcpy(*outbuf, *inbuf, n);
    *inbuf += n;
    *outbuf += n;
    *inbytesleft -= n;
    *outbytesleft -= n;
    if (*inbytesleft != 0) { errno = E2BIG; return (size_t)-1; }
    return 0;
}
int iconv_close(iconv_t cd) {
    (void)cd;
    return 0;
}
EOF
    ${CC} --sysroot="${LLVM}/sysroot" -target aarch64-linux-android26 -I"${PREFIX}/include" -c /tmp/iconv_shim.c -o /tmp/iconv_shim.o
    ${AR} rcs "${PREFIX}/lib/libiconv.a" /tmp/iconv_shim.o
    mkdir -p "${LLVM}/sysroot/usr/lib/aarch64-linux-android/26"
    cp "${PREFIX}/lib/libiconv.a" "${LLVM}/sysroot/usr/lib/aarch64-linux-android/26/libiconv.a"
    success "libiconv shim"
else
    log "libiconv shim already built"
fi

# ── glib ──
if [ ! -f "${PREFIX}/lib/libglib-2.0.a" ]; then
    log "Building glib (this takes a while)..."
    fetch "https://download.gnome.org/sources/glib/2.82/glib-2.82.5.tar.xz" "glib-2.82.5.tar.xz"
    [ -d glib-2.82.5 ] || tar xf glib-2.82.5.tar.xz
    cd glib-2.82.5
    meson setup _build --cross-file /tmp/cross-android-aarch64.ini --prefix "${PREFIX}" --default-library static -Dselinux=disabled -Dlibmount=disabled > /dev/null 2>&1
    ninja -C _build install > /dev/null 2>&1
    cd ..
    success "glib"
else
    log "glib already built"
fi

# ── pixman ──
if [ ! -f "${PREFIX}/lib/libpixman-1.a" ]; then
    log "Building pixman..."
    fetch "https://cairographics.org/releases/pixman-0.44.2.tar.xz" "pixman-0.44.2.tar.xz"
    [ -d pixman-0.44.2 ] || tar xf pixman-0.44.2.tar.xz
    cd pixman-0.44.2
    meson setup _build --cross-file /tmp/cross-android-aarch64.ini --prefix "${PREFIX}" --default-library static -Da64-neon=disabled > /dev/null 2>&1
    ninja -C _build install > /dev/null 2>&1
    cd ..
    success "pixman"
else
    log "pixman already built"
fi

# ── libattr ──
if [ ! -f "${PREFIX}/lib/libattr.a" ]; then
    log "Building libattr..."
    fetch "https://download.savannah.gnu.org/releases/attr/attr-2.5.2.tar.gz" "attr-2.5.2.tar.gz"
    [ -d attr-2.5.2 ] || tar xf attr-2.5.2.tar.gz
    cd attr-2.5.2
    ./configure --host=aarch64-linux-android --prefix="${PREFIX}" --enable-static --disable-shared CC="${CC}" > /dev/null 2>&1
    make -j$(nproc) > /dev/null 2>&1 && make install > /dev/null 2>&1
    cp "${PREFIX}/lib/libattr.a" "${LLVM}/sysroot/usr/lib/aarch64-linux-android/26/libattr.a" 2>/dev/null || true
    cd ..
    success "libattr"
else
    log "libattr already built"
fi

# ── libucontext ──
if [ ! -f "${PREFIX}/lib/libucontext.a" ]; then
    log "Building libucontext..."
    git clone --depth=1 https://github.com/kaniini/libucontext.git /tmp/libucontext 2>/dev/null || true
    make -C /tmp/libucontext ARCH=aarch64 CC="${CC}" EXPORT_UNPREFIXED=yes > /dev/null 2>&1
    install -Dm644 /tmp/libucontext/libucontext.a "${PREFIX}/lib/libucontext.a"
    install -Dm644 /tmp/libucontext/include/libucontext/libucontext.h "${PREFIX}/include/libucontext/libucontext.h"
    install -Dm644 /tmp/libucontext/arch/common/include/libucontext/bits.h "${PREFIX}/include/libucontext/bits.h"
    cat > "${PREFIX}/include/ucontext.h" << 'EOF'
#ifndef PODROID_UCONTEXT_SHIM_H
#define PODROID_UCONTEXT_SHIM_H
#include_next <ucontext.h>
#include <libucontext/libucontext.h>
#define getcontext libucontext_getcontext
#define makecontext libucontext_makecontext
#define setcontext libucontext_setcontext
#define swapcontext libucontext_swapcontext
#endif
EOF
    success "libucontext"
else
    log "libucontext already built"
fi

# ── libusb ──
if [ ! -f "${PREFIX}/lib/libusb-1.0.a" ]; then
    log "Building libusb..."
    fetch "https://github.com/libusb/libusb/releases/download/v1.0.27/libusb-1.0.27.tar.bz2" "libusb-1.0.27.tar.bz2"
    [ -d libusb-1.0.27 ] || tar xf libusb-1.0.27.tar.bz2
    cd libusb-1.0.27
    ./configure --host=aarch64-linux-android --prefix="${PREFIX}" --enable-static --disable-shared --disable-udev CC="${CC}" > /dev/null 2>&1
    make -j$(nproc) > /dev/null 2>&1 && make install > /dev/null 2>&1
    cd ..
    success "libusb"
else
    log "libusb already built"
fi

# ── libslirp ──
if [ ! -f "${PREFIX}/lib/libslirp.a" ]; then
    log "Building libslirp..."
    fetch "https://gitlab.freedesktop.org/slirp/libslirp/-/archive/v4.7.0/libslirp-v4.7.0.tar.gz" "libslirp-v4.7.0.tar.gz"
    [ -d libslirp-v4.7.0 ] || tar xf libslirp-v4.7.0.tar.gz
    cd libslirp-v4.7.0
    meson setup _build --cross-file /tmp/cross-android-aarch64.ini --prefix "${PREFIX}" --default-library static > /dev/null 2>&1
    ninja -C _build install > /dev/null 2>&1
    cd ..
    success "libslirp"
else
    log "libslirp already built"
fi

# ── QEMU ──
if [ ! -d "${QEMU_DIR}" ]; then
    log "Downloading QEMU ${QEMU_VERSION}..."
    fetch "https://download.qemu.org/${QEMU_DIR}.tar.xz" "${QEMU_DIR}.tar.xz"
    [ -d "${QEMU_DIR}" ] || tar xf "${QEMU_DIR}.tar.xz"
fi

log "Patching QEMU for Android..."
cd "${QEMU_DIR}"
sed -i "s/rt = cc.find_library('rt', required: true)/rt = cc.find_library('rt', required: false)/" meson.build
printf '#undef st_atime_nsec\n#undef st_mtime_nsec\n#undef st_ctime_nsec\n' | cat - fsdev/9p-marshal.h > /tmp/9p-marshal.h && mv /tmp/9p-marshal.h fsdev/9p-marshal.h
printf '# disabled for Android Bionic\n' > contrib/ivshmem-server/meson.build
printf '# disabled for Android Bionic\n' > contrib/ivshmem-client/meson.build

# shm shim
cat > /tmp/shm_shim.h << 'EOF'
#ifndef PODROID_SHM_SHIM_H
#define PODROID_SHM_SHIM_H
#include <sys/mman.h>
#include <fcntl.h>
#include <unistd.h>
static inline int shm_open(const char *name, int oflag, mode_t mode) {
    (void)name; (void)oflag; (void)mode; return -1;
}
static inline int shm_unlink(const char *name) { (void)name; return -1; }
#endif
EOF

cat > /tmp/shm_stub.c << 'EOF'
#include <sys/mman.h>
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>
int shm_open(const char *name, int oflag, mode_t mode) {
    (void)name; (void)oflag; (void)mode; errno = ENOSYS; return -1;
}
int shm_unlink(const char *name) { (void)name; errno = ENOSYS; return -1; }
EOF

${CC} --sysroot="${LLVM}/sysroot" -target aarch64-linux-android26 -c /tmp/shm_stub.c -o /tmp/shm_stub.o
${AR} rcs "${PREFIX}/lib/libshm.a" /tmp/shm_stub.o

# qemu_jmp stub
cat > /tmp/qemu_jmp.S << 'EOF'
.text
.global qemu_jmp
.type qemu_jmp, @function
qemu_jmp:
    br x0
EOF
${CC} --sysroot="${LLVM}/sysroot" -target aarch64-linux-android26 -c /tmp/qemu_jmp.S -o /tmp/qemu_jmp.o
${AR} rcs "${PREFIX}/lib/libqemujmp.a" /tmp/qemu_jmp.o

# libusb Android patch
sed -i 's@^    rc = libusb_init(&ctx);@#if defined(__ANDROID__)\n    libusb_set_option(NULL, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);\n#endif\n    rc = libusb_init(\&ctx);@' hw/usb/host-libusb.c 2>/dev/null || true

log "Configuring QEMU (aarch64 + x86_64)..."
./configure \
    --cc="${CC}" \
    --cross-prefix="${LLVM}/bin/llvm-" \
    --extra-cflags="-fPIC -DANDROID -include /tmp/shm_shim.h -I${PREFIX}/include -I${PREFIX}/include/glib-2.0 -I${PREFIX}/lib/glib-2.0/include" \
    --extra-ldflags="-L${PREFIX}/lib -Wl,-z,max-page-size=16384 ${PREFIX}/lib/libucontext.a ${PREFIX}/lib/libshm.a ${PREFIX}/lib/libqemujmp.a" \
    --prefix=/tmp/qemu-out \
    --target-list=aarch64-softmmu,x86_64-softmmu \
    --enable-tcg --enable-slirp --enable-virtfs --enable-libusb --enable-pie \
    --disable-docs --disable-gtk --disable-sdl --disable-vnc --disable-vhost-user --disable-plugins \
    --with-coroutine=ucontext \
    > /tmp/qemu-configure.log 2>&1 || error "QEMU configure failed. Check /tmp/qemu-configure.log"

log "Building QEMU (this takes 15-30 minutes)..."
make -j$(nproc) > /tmp/qemu-build.log 2>&1 && make install > /dev/null 2>&1 || error "QEMU build failed. Check /tmp/qemu-build.log"

# ── Soname fix and copy to jniLibs ──
log "Preparing x86_64 .so..."
cp /tmp/qemu-out/bin/qemu-system-x86_64 /tmp/qemu-out/libqemu-system-x86_64.so

# Also copy slirp shared lib if needed
if [ -f /tmp/qemu-out/lib/libslirp.so.0 ]; then
    cp /tmp/qemu-out/lib/libslirp.so.0 /tmp/qemu-out/libslirp.so
    patchelf --set-soname libslirp.so /tmp/qemu-out/libslirp.so
fi
patchelf --replace-needed libslirp.so.0 libslirp.so /tmp/qemu-out/libqemu-system-x86_64.so 2>/dev/null || true

# Verify 16KB alignment
log "Verifying 16KB page alignment..."
if command -v llvm-readelf > /dev/null 2>&1; then
    READ_ELF="${LLVM}/bin/llvm-readelf"
else
    READ_ELF="readelf"
fi
ALIGNED=$($READ_ELF -l /tmp/qemu-out/libqemu-system-x86_64.so 2>/dev/null | grep LOAD | head -1 | grep -oE '0x[0-9a-fA-F]+' | tail -1)
if [ -n "$ALIGNED" ]; then
    ALIGN_VAL=$((ALIGNED))
    if [ $ALIGN_VAL -ge 0x4000 ]; then
        success "16KB aligned (0x$(printf '%x' $ALIGN_VAL))"
    else
        error "NOT 16KB aligned! Align=$ALIGNED"
    fi
fi

mkdir -p "${JNILIBS}"
cp /tmp/qemu-out/libqemu-system-x86_64.so "${JNILIBS}/"
success "libqemu-system-x86_64.so installed to jniLibs"
ls -lh "${JNILIBS}/libqemu-system-x86_64.so"
