#!/usr/bin/env bash
# Builds mediatest for 64-bit (x86_64) and 32-bit (i386) into out/, and
# generates tiny synthetic test clips (h264_aac.mp4, wmv_wma.wmv, test.mp3)
# when ffmpeg is installed on the host.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out

compile() {
  x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/mediatest64.exe mediatest.c \
    -lole32 -lmfplat -lmfreadwrite -lmfuuid -luuid -lm
  i686-w64-mingw32-clang   -O2 -Wall -Werror -o out/mediatest32.exe mediatest.c \
    -lole32 -lmfplat -lmfreadwrite -lmfuuid -luuid -lm
}

if command -v x86_64-w64-mingw32-clang >/dev/null 2>&1; then
  compile
else
  engine="${AMPHORA_ENGINE:-$(cd ../../../amphora-engine && pwd -P)}"
  if command -v orb >/dev/null 2>&1; then
    orb -m bst-amd64 sh -c "cd '$engine' && ./bst shell --mount '$PWD' /w sdk/toolchain.bst -- sh -eu -c '
      export PATH=/opt/llvm-mingw/bin:\$PATH
      cd /w
      x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/mediatest64.exe mediatest.c -lole32 -lmfplat -lmfreadwrite -lmfuuid -luuid -lm
      i686-w64-mingw32-clang   -O2 -Wall -Werror -o out/mediatest32.exe mediatest.c -lole32 -lmfplat -lmfreadwrite -lmfuuid -luuid -lm
    '"
  else
    src="$PWD"
    ( cd "$engine" && ./bst shell --mount "$src" /w sdk/toolchain.bst -- sh -eu -c '
      export PATH=/opt/llvm-mingw/bin:$PATH
      cd /w
      x86_64-w64-mingw32-clang -O2 -Wall -Werror -o out/mediatest64.exe mediatest.c -lole32 -lmfplat -lmfreadwrite -lmfuuid -luuid -lm
      i686-w64-mingw32-clang   -O2 -Wall -Werror -o out/mediatest32.exe mediatest.c -lole32 -lmfplat -lmfreadwrite -lmfuuid -luuid -lm
    ' )
  fi
fi

if command -v ffmpeg >/dev/null 2>&1; then
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i testsrc=duration=1:size=160x120:rate=30 \
    -f lavfi -i sine=frequency=440:duration=1:sample_rate=44100 \
    -c:v libx264 -pix_fmt yuv420p -profile:v baseline -c:a aac -b:a 64k -movflags +faststart \
    out/h264_aac.mp4
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i testsrc=duration=1:size=160x120:rate=30 \
    -f lavfi -i sine=frequency=440:duration=1:sample_rate=44100 \
    -c:v wmv2 -b:v 200k -c:a wmav2 -b:a 64k \
    out/wmv_wma.wmv
  ffmpeg -y -hide_banner -loglevel error \
    -f lavfi -i sine=frequency=440:duration=1:sample_rate=44100 \
    -c:a libmp3lame -b:a 64k \
    out/test.mp3
fi
ls -l out
