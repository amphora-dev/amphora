#!/usr/bin/env bash
# Builds dnstest64.exe and dnstest32.exe into out/ using amphora-engine's
# sdk/toolchain.bst (or llvm-mingw directly if on PATH).
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out

compile() {
  x86_64-w64-mingw32-clang -O2 -Wall -o out/dnstest64.exe dnstest.c -ldnsapi -liphlpapi -lws2_32
  i686-w64-mingw32-clang   -O2 -Wall -o out/dnstest32.exe dnstest.c -ldnsapi -liphlpapi -lws2_32
}

if command -v x86_64-w64-mingw32-clang >/dev/null 2>&1; then
  compile
else
  engine="${AMPHORA_ENGINE:-$(cd ../../../amphora-engine && pwd -P)}"
  orb -m bst-amd64 sh -c "cd '$engine' && ./bst shell --mount '$PWD' /w sdk/toolchain.bst -- sh -eu -c '
    export PATH=/opt/llvm-mingw/bin:\$PATH
    cd /w
    x86_64-w64-mingw32-clang -O2 -Wall -o out/dnstest64.exe dnstest.c -ldnsapi -liphlpapi -lws2_32
    i686-w64-mingw32-clang   -O2 -Wall -o out/dnstest32.exe dnstest.c -ldnsapi -liphlpapi -lws2_32
  '"
fi
ls -l out
