#!/usr/bin/env bash
# Builds audiotest for 64-bit (x86_64) and 32-bit (i386) into out/.
# Runs inside amphora-engine's sdk/toolchain.bst sandbox (which provides
# /opt/llvm-mingw/bin) via OrbStack bst-amd64, or directly when llvm-mingw is
# on PATH.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out

compile() {
  x86_64-w64-mingw32-clang -O2 -Wall -o out/audiotest64.exe audiotest.c -lole32 -ldsound -lwinmm -luuid -lm
  i686-w64-mingw32-clang   -O2 -Wall -o out/audiotest32.exe audiotest.c -lole32 -ldsound -lwinmm -luuid -lm
}

if command -v x86_64-w64-mingw32-clang >/dev/null 2>&1; then
  compile
else
  engine="${AMPHORA_ENGINE:-$(cd ../../../amphora-engine && pwd -P)}"
  orb -m bst-amd64 sh -c "cd '$engine' && ./bst shell --mount '$PWD' /w sdk/toolchain.bst -- sh -eu -c '
    export PATH=/opt/llvm-mingw/bin:\$PATH
    cd /w
    x86_64-w64-mingw32-clang -O2 -Wall -o out/audiotest64.exe audiotest.c -lole32 -ldsound -lwinmm -luuid -lm
    i686-w64-mingw32-clang   -O2 -Wall -o out/audiotest32.exe audiotest.c -lole32 -ldsound -lwinmm -luuid -lm
  '"
fi
ls -l out
