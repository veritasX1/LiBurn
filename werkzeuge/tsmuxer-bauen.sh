#!/usr/bin/env bash
# Card 989fc8a1 (B8): tsMuxeR 2.7.0 (Apache 2.0, justdan96/tsMuxer) builds the AVCHD disc – BDMV/index.bdmv,
# MovieObject.bdmv, PLAYLIST/*.mpls, CLIPINF/*.clpi, STREAM/*.m2ts (with its entry-point maps) – and writes it straight as
# an ISO with UDF 2.50. Built for Android arm64 without freetype (no text subtitles), zlib from the NDK.
# Put into the app as jniLibs/arm64-v8a/libtsmuxer.so.
set -euo pipefail
Q=${1:-$HOME/LiBurn-nativ/quellen}/tsMuxer-2.7.0
NDK=${NDK:-$HOME/Android/Sdk/ndk/28.2.13676358}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
API=29
HIER=$(cd "$(dirname "$0")" && pwd)
ZIEL=$HIER/../app/src/main/jniLibs/arm64-v8a
BAU=$HOME/LiBurn-nativ/bau-tsmuxer
rm -rf "$BAU"; mkdir -p "$BAU/o" "$ZIEL"
cp -r "$Q/tsMuxer" "$Q/libmediation" "$BAU/"
cp "$HIER/tsmuxer/textSubtitlesRenderFT.h" "$BAU/tsMuxer/osdep/textSubtitlesRenderFT.h"
printf '#include "textSubtitlesRenderFT.h"\n' > "$BAU/tsMuxer/osdep/textSubtitlesRenderFT.cpp"
CXX="$TC/bin/aarch64-linux-android$API-clang++"
printf '#define TSMUXER_VERSION "2.7.0"\n' > "$BAU/version.h"
FLAGS="-std=c++17 -O2 -fPIC -D_FILE_OFFSET_BITS=64 -include $BAU/version.h -I$BAU/libmediation -I$BAU/tsMuxer -w"
QUELLEN=$(sed -n '/add_executable (tsmuxer/,/)/p' "$Q/tsMuxer/CMakeLists.txt" | grep -o '[A-Za-z0-9_]*\.cpp' | sed "s|^|$BAU/tsMuxer/|")
QUELLEN="$QUELLEN $BAU/tsMuxer/osdep/textSubtitlesRenderFT.cpp $BAU/libmediation/types/types.cpp $BAU/libmediation/system/terminatablethread.cpp $BAU/libmediation/fs/osdep/file_unix.cpp $BAU/libmediation/fs/osdep/directory_unix.cpp"
echo $QUELLEN | tr ' ' '\n' | xargs -P 2 -I{} sh -c 'nice -n 19 '"$CXX $FLAGS"' -c "{}" -o "'"$BAU"'/o/$(echo "{}" | md5sum | cut -c1-12).o"'
"$CXX" -o "$ZIEL/libtsmuxer.so" "$BAU"/o/*.o -lz -static-libstdc++ -pie -Wl,--gc-sections -s
"$TC/bin/llvm-readelf" -d "$ZIEL/libtsmuxer.so" | grep NEEDED
ls -la "$ZIEL/libtsmuxer.so"
