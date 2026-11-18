#!/usr/bin/env bash
# Card 98cd85a0 (B4): FFmpeg for the video DVD – only what LiBurn needs: decoding camcorder files (H.264/HEVC/MPEG-2/
# MPEG-4/DV, AAC/AC-3/MP2/PCM), encoding DVD video (MPEG-2, AC-3), the DVD muxer (VOB with NAV packs). Since B8 GPL (x264; was
# LGPL before). Card B7 (own camcorder DVDs): MKV/MP4 out, AAC, and H.264 through the phone's own encoder (MediaCodec
# via the NDK – no Java needed). Built as the ffmpeg program and put into the app as jniLibs/arm64-v8a/libffmpeg.so – Android unpacks it
# as a file the app may start (like LiDio's native programs).
#
#   werkzeuge/ffmpeg-bauen.sh [~/LiBurn-nativ/quellen/ffmpeg-7.1.1]
set -euo pipefail
QUELLE=${1:-$HOME/LiBurn-nativ/quellen/ffmpeg-7.1.1}
NDK=${NDK:-$HOME/Android/Sdk/ndk/28.2.13676358}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
API=29
ZIEL=$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs/arm64-v8a
BAU=$HOME/LiBurn-nativ/bau-ffmpeg
mkdir -p "$BAU" "$ZIEL"
# Card 989fc8a1 (B8, AVCHD disc): x264 (GPL) for H.264 1080i50 – the phone's own encoder only makes progressive pictures,
# AVCHD/Blu-ray want 1080 interlaced (50i). Static, no program, assembler on (NEON).
X264=${X264:-$HOME/LiBurn-nativ/quellen/x264-stable}
XBAU=$HOME/LiBurn-nativ/bau-x264
rm -rf "$XBAU"; mkdir -p "$XBAU/inst"
(cd "$XBAU" && CC="$TC/bin/aarch64-linux-android$API-clang" AR="$TC/bin/llvm-ar" RANLIB="$TC/bin/llvm-ranlib" STRINGS="$TC/bin/llvm-strings" \
  "$X264"/configure --host=aarch64-linux-android --cross-prefix="$TC/bin/llvm-" --sysroot="$TC/sysroot" \
  --enable-static --enable-pic --disable-cli --disable-opencl --bit-depth=8 --chroma-format=420 \
  --prefix="$XBAU/inst" > configure.log && nice -n 19 make -j2 > make.log 2>&1 && make install > /dev/null)
export PKG_CONFIG_PATH=$XBAU/inst/lib/pkgconfig PKG_CONFIG_LIBDIR=$XBAU/inst/lib/pkgconfig
cd "$BAU"
"$QUELLE"/configure \
  --target-os=android --arch=aarch64 --cpu=armv8-a --enable-cross-compile \
  --cc="$TC/bin/aarch64-linux-android$API-clang" --cxx="$TC/bin/aarch64-linux-android$API-clang++" \
  --nm="$TC/bin/llvm-nm" --ar="$TC/bin/llvm-ar" --ranlib="$TC/bin/llvm-ranlib" --strip="$TC/bin/llvm-strip" \
  --sysroot="$TC/sysroot" --enable-pic --disable-shared --enable-static \
  --enable-gpl --enable-libx264 --pkg-config=pkg-config --pkg-config-flags=--static \
  --disable-doc --disable-debug --disable-network --disable-autodetect --disable-everything \
  --disable-ffplay --disable-ffprobe --enable-ffmpeg --enable-zlib \
  --enable-avfilter --enable-swscale --enable-swresample \
  --enable-jni --enable-mediacodec \
  --enable-encoder=mpeg2video,ac3,ac3_fixed,mp2,pcm_s16le,mjpeg,png,aac,h264_mediacodec,libx264 \
  --enable-decoder=h264,hevc,mpeg2video,mpeg1video,mpeg4,mjpeg,dvvideo,aac,ac3,eac3,mp2,mp3,pcm_s16le,pcm_s16be,pcm_s24le,pcm_dvd,opus,vorbis,flac,png \
  --enable-parser=h264,hevc,mpegvideo,mpeg4video,aac,ac3,mpegaudio,opus,vorbis,flac,dvd_nav,mjpeg,png \
  --enable-demuxer=mov,mpegts,mpegps,avi,matroska,dv,mjpeg,image2,wav,flac,ogg,mp3,aac,mpegvideo,ac3,ffmetadata \
  --enable-muxer=mpeg2dvd,mpeg2vob,mpeg2video,ac3,null,image2,wav,matroska,mp4 \
  --enable-protocol=file,pipe,fd \
  --enable-filter=scale,yadif,bwdif,fps,setsar,setdar,pad,crop,aresample,format,aformat,setfield,fieldorder,null,anull,volume,apad,atrim,trim,tpad,concat,transpose,hflip,vflip,color,anullsrc,nullsrc,tinterlace,interlace,drawbox,overlay,select,thumbnail,scale2ref,loudnorm \
  --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb,aac_adtstoasc,extract_extradata,h264_metadata \
  --extra-cflags="-O2 -I$XBAU/inst/include" --extra-ldflags="-L$XBAU/inst/lib" > configure.log
nice -n 19 make -j2 > make.log 2>&1
"$TC/bin/llvm-strip" -o "$ZIEL/libffmpeg.so" ffmpeg
ls -la "$ZIEL/libffmpeg.so"
