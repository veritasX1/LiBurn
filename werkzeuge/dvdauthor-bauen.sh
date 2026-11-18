#!/usr/bin/env bash
# Card 98cd85a0 (B4): dvdauthor (GPL, Scott Smith / Lawrence D'Oliveiro) builds the DVD's structure – VIDEO_TS.IFO, the
# title set's IFO/BUP, the NAV packs' pointers in the VOBs. Only the dvdauthor program (no spumux, so no libpng/freetype),
# with libxml2 (MIT) built static. Put into the app as jniLibs/arm64-v8a/libdvdauthor.so. Also spumux (the DVD menu's
# button highlights, from PNG pictures) with libpng (libpng licence) static – as libspumux.so.
set -euo pipefail
Q=${1:-$HOME/LiBurn-nativ/quellen}
NDK=${NDK:-$HOME/Android/Sdk/ndk/28.2.13676358}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
API=29
CMAKE=$(ls -d "$HOME"/Android/Sdk/cmake/*/bin | tail -1)/cmake
ZIEL=$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs/arm64-v8a
BAU=$HOME/LiBurn-nativ/bau-dvdauthor
mkdir -p "$BAU/xml" "$BAU/xml-inst" "$ZIEL"

# libxml2, static, nothing from the network, no Python
"$CMAKE" -G Ninja -DCMAKE_MAKE_PROGRAM="$(dirname "$CMAKE")/ninja" -S "$Q/libxml2-2.13.5" -B "$BAU/xml" \
  -DCMAKE_SYSTEM_NAME=Linux -DCMAKE_SYSTEM_PROCESSOR=aarch64 \
  -DCMAKE_C_COMPILER="$TC/bin/aarch64-linux-android$API-clang" -DCMAKE_AR="$TC/bin/llvm-ar" -DCMAKE_RANLIB="$TC/bin/llvm-ranlib" \
  -DCMAKE_C_FLAGS="-fPIC" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
  -DCMAKE_INSTALL_PREFIX="$BAU/xml-inst" -DLIBXML2_WITH_PYTHON=OFF -DLIBXML2_WITH_LZMA=OFF -DLIBXML2_WITH_ZLIB=OFF \
  -DLIBXML2_WITH_ICU=OFF -DLIBXML2_WITH_HTTP=OFF -DLIBXML2_WITH_FTP=OFF -DLIBXML2_WITH_PROGRAMS=OFF -DLIBXML2_WITH_TESTS=OFF \
  -DLIBXML2_WITH_ICONV=ON > "$BAU/xml-cmake.log"
nice -n 19 "$CMAKE" --build "$BAU/xml" -j2 > "$BAU/xml-make.log"
"$CMAKE" --install "$BAU/xml" > /dev/null

# dvdauthor's own config (what configure would find on Android/bionic)
cat > "$BAU/config.h" <<'H'
#define DEFAULT_VIDEO_FORMAT 1
#define HAVE_GETOPT_H 1
#define HAVE_GETOPT_LONG 1
#define HAVE_ICONV 1
#define ICONV_CONST
#define HAVE_INTTYPES_H 1
#define HAVE_STDBOOL_H 1
#define HAVE_STDINT_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRINGS_H 1
#define HAVE_STRING_H 1
#define HAVE_STRNDUP 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_UNISTD_H 1
#define HAVE__BOOL 1
#define STDC_HEADERS 1
#define PACKAGE "dvdauthor"
#define PACKAGE_NAME "dvdauthor"
#define PACKAGE_VERSION "0.7.2"
#define PACKAGE_STRING "dvdauthor 0.7.2"
#define PACKAGE_TARNAME "dvdauthor"
#define PACKAGE_BUGREPORT ""
#define PACKAGE_URL ""
#define VERSION "0.7.2"
#define _FILE_OFFSET_BITS 64
H
S=$Q/dvdauthor/src
"$TC/bin/aarch64-linux-android$API-clang" -O2 -fPIE -pie -DHAVE_CONFIG_H -I"$BAU" -I"$S" -I"$BAU/xml-inst/include/libxml2" \
  -DSYSCONFDIR='"/etc"' -w \
  "$S/dvdauthor.c" "$S/dvdcompile.c" "$S/dvdvml.c" "$S/dvdvmy.c" "$S/dvdifo.c" "$S/dvdvob.c" "$S/dvdpgc.c" \
  "$S/dvdcli.c" "$S/readxml.c" "$S/conffile.c" "$S/compat.c" \
  "$BAU/xml-inst/lib/libxml2.a" -lm -o "$BAU/dvdauthor"
"$TC/bin/llvm-strip" -o "$ZIEL/libdvdauthor.so" "$BAU/dvdauthor"
ls -la "$ZIEL/libdvdauthor.so"

# spumux: libpng (static, the NDK's zlib), then the spumux sources without freetype/ImageMagick (PNG pictures only)
mkdir -p "$BAU/png" "$BAU/png-inst"
"$CMAKE" -G Ninja -DCMAKE_MAKE_PROGRAM="$(dirname "$CMAKE")/ninja" -S "$Q/libpng-1.6.44" -B "$BAU/png" \
  -DCMAKE_SYSTEM_NAME=Linux -DCMAKE_SYSTEM_PROCESSOR=aarch64 \
  -DCMAKE_C_COMPILER="$TC/bin/aarch64-linux-android$API-clang" -DCMAKE_AR="$TC/bin/llvm-ar" -DCMAKE_RANLIB="$TC/bin/llvm-ranlib" \
  -DCMAKE_C_FLAGS="-fPIC" -DCMAKE_BUILD_TYPE=Release -DPNG_SHARED=OFF -DPNG_STATIC=ON -DPNG_TESTS=OFF -DPNG_TOOLS=OFF \
  -DPNG_ARM_NEON=off -DZLIB_INCLUDE_DIR="$TC/sysroot/usr/include" \
  -DZLIB_LIBRARY="$TC/sysroot/usr/lib/aarch64-linux-android/$API/libz.so" -DCMAKE_INSTALL_PREFIX="$BAU/png-inst" > "$BAU/png-cmake.log"
nice -n 19 "$CMAKE" --build "$BAU/png" -j2 > "$BAU/png-make.log"
"$CMAKE" --install "$BAU/png" > /dev/null
"$TC/bin/aarch64-linux-android$API-clang" -O2 -fPIE -pie -DHAVE_CONFIG_H -I"$BAU" -I"$S" -I"$BAU/xml-inst/include/libxml2" \
  -I"$BAU/png-inst/include" -DSYSCONFDIR='"/etc"' -w \
  "$S/subgen.c" "$S/subgen-parse-xml.c" "$S/readxml.c" "$S/subgen-encode.c" "$S/subgen-image.c" "$S/conffile.c" "$S/compat.c" \
  "$S/subrender.c" "$S/subreader.c" "$S/subfont.c" "$(dirname "$0")/dvdauthor/ohne-freetype.c" \
  "$BAU/png-inst/lib/libpng16.a" "$BAU/xml-inst/lib/libxml2.a" -lz -lm -o "$BAU/spumux"
"$TC/bin/llvm-strip" -o "$ZIEL/libspumux.so" "$BAU/spumux"
ls -la "$ZIEL/libspumux.so"
