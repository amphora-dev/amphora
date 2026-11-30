#!/usr/bin/env bash
# Builds synctest64.exe, fsyncstress64.exe, and p0test64.exe into out/ using
# amphora-engine's sdk/toolchain.bst (or llvm-mingw directly if on PATH).
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out

compile() {
  x86_64-w64-mingw32-clang -O2 -Wall -o out/synctest64.exe synctest.c
  x86_64-w64-mingw32-clang -O2 -Wall -o out/fsyncstress64.exe fsyncstress.c
  x86_64-w64-mingw32-clang -O2 -Wall -o out/p0test64.exe p0test.c
}

if command -v x86_64-w64-mingw32-clang >/dev/null 2>&1; then
  compile
else
  engine="${AMPHORA_ENGINE:-$(cd ../../../amphora-engine && pwd -P)}"
  orb -m bst-amd64 sh -c "cd '$engine' && ./bst shell --mount '$PWD' /w sdk/toolchain.bst -- sh -eu -c '
    export PATH=/opt/llvm-mingw/bin:\$PATH
    cd /w
    x86_64-w64-mingw32-clang -O2 -Wall -o out/synctest64.exe synctest.c
    x86_64-w64-mingw32-clang -O2 -Wall -o out/fsyncstress64.exe fsyncstress.c
    x86_64-w64-mingw32-clang -O2 -Wall -o out/p0test64.exe p0test.c
  '"
fi
ls -l out
