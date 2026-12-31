#!/bin/sh
# Builds the programs in modules/standalone-runtime/.../jniLibs that aren't ours:
#   libmuslld.so  musl's program loader (MIT), with musl-android.patch
#   libbash.so    GNU bash (GPL-3.0-or-later), unmodified, linked with that musl
#   libptyrun.so  ptyrun.c, gives a program a terminal
# Needs a cross compiler: apt install gcc-aarch64-linux-gnu bison make patch curl
# usage: build.sh WORKDIR [arm64-v8a|x86_64] [OUTDIR]
set -eu
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$1"; work=$(cd "$1" && pwd); abi=${2:-arm64-v8a}
out=${3:-$here/../../modules/standalone-runtime/android/src/main/jniLibs/$abi}
mkdir -p "$out"; out=$(cd "$out" && pwd)
case $abi in
  arm64-v8a) arch=aarch64; host=aarch64-linux-gnu ;;
  x86_64) arch=x86_64; host=x86_64-linux-gnu ;;
  *) echo "unknown ABI $abi" >&2; exit 2 ;;
esac
jobs=${JOBS:-3}
get() { # file url sha256
  [ -f "$work/$1" ] || curl -fsSL -o "$work/$1" "$2"
  echo "$3  $work/$1" | sha256sum -c - >/dev/null || { echo "$1: wrong checksum" >&2; exit 1; }
}
get musl-1.2.5.tar.gz https://musl.libc.org/releases/musl-1.2.5.tar.gz a9a118bbe84d8764da0ea0d28b3ab3fae8477fc7e4085d90102b8596fc7c75e4
get bash-5.2.37.tar.gz https://ftp.gnu.org/gnu/bash/bash-5.2.37.tar.gz 9599b22ecd1d5787ad7d3b7bf0c59f312b3396d1e281175dd1f8a4014da621ff
b=$work/$abi; rm -rf "$b"; mkdir -p "$b"; cd "$b"
tar xzf "$work/musl-1.2.5.tar.gz"; tar xzf "$work/bash-5.2.37.tar.gz"

cd "$b/musl-1.2.5"; patch -p1 -s < "$here/musl-android.patch"
if [ $arch = x86_64 ]; then
  # Only for testing on an emulator: apps there may not use these old calls.
  for c in open stat lstat access pipe select dup2 fork vfork rename mkdir rmdir creat link unlink symlink readlink chmod chown lchown \
    getdents alarm pause poll epoll_create epoll_wait eventfd signalfd inotify_init utime utimes futimesat mknod ustat getpgrp time; do
    sed -i "/^#define __NR_$c[[:space:]]/d" arch/x86_64/bits/syscall.h.in
  done
fi
CC=$host-gcc CROSS_COMPILE=$host- ./configure --prefix="$b/root" --target=$arch --syslibdir="$b/root/lib" LDFLAGS="-Wl,-z,max-page-size=16384" > "$b/log" 2>&1
make -j"$jobs" install >> "$b/log" 2>&1
$host-strip -o "$out/libmuslld.so" "$b/root/lib/libc.so"

export REALGCC=$host-gcc
cc="$b/root/bin/musl-gcc -static -Os -Wl,-z,max-page-size=16384"
$cc -Wall -o "$b/ptyrun" "$here/ptyrun.c"
$host-strip -o "$out/libptyrun.so" "$b/ptyrun"

cd "$b/bash-5.2.37"
# The answers configure can't find out without running a program for the phone.
CC="$cc" CC_FOR_BUILD=gcc CFLAGS="-Os -std=gnu89 -w" ./configure --host=$arch-linux-musl --without-bash-malloc --disable-nls --enable-static-link \
  bash_cv_getcwd_malloc=yes bash_cv_func_sigsetjmp=present bash_cv_func_strcoll_broken=no bash_cv_job_control_missing=present \
  bash_cv_sys_named_pipes=present bash_cv_printf_a_format=yes bash_cv_wcontinued_broken=no bash_cv_getenv_redef=yes >> "$b/log" 2>&1
make -j"$jobs" bash >> "$b/log" 2>&1
$host-strip -o "$out/libbash.so" bash
chmod 755 "$out"/libmuslld.so "$out"/libbash.so "$out"/libptyrun.so
ls -l "$out"
