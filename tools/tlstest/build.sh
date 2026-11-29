#!/usr/bin/env bash
# Builds tlstest64.exe (bcrypt AES + WinHTTP HTTPS) into out/.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out

if command -v x86_64-w64-mingw32-clang >/dev/null 2>&1; then
  x86_64-w64-mingw32-clang -O2 -Wall -o out/tlstest64.exe tlstest.c -lbcrypt -lwinhttp
  i686-w64-mingw32-clang   -O2 -Wall -o out/tlstest32.exe tlstest.c -lbcrypt -lwinhttp
else
  engine="${AMPHORA_ENGINE:-$(cd ../../../amphora-engine && pwd -P)}"
  orb -m bst-amd64 sh -c "cd '$engine' && ./bst shell --mount '$PWD' /w sdk/toolchain.bst -- sh -eu -c '
    export PATH=/opt/llvm-mingw/bin:\$PATH
    cd /w
    x86_64-w64-mingw32-clang -O2 -Wall -o out/tlstest64.exe tlstest.c -lbcrypt -lwinhttp
    i686-w64-mingw32-clang   -O2 -Wall -o out/tlstest32.exe tlstest.c -lbcrypt -lwinhttp
  '"
fi
ls -l out
