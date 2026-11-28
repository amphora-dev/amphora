#!/usr/bin/env bash
# Start and end sessions on the device without going through the app's screens:
# the debug build has an activity for it (app/src/debug, RunActivity), which does
# through the SDK what a user does with taps. Everything here returns as soon as
# what it waits for has happened; nothing sleeps a fixed time.
#
#   run.sh start <exe> ["<arguments>"] [setting=value ...]
#                              start <exe> as a game (added to the library when it is not
#                              there) with exactly these per-game settings; ends a session
#                              that is still running first. <exe> is a path on the device;
#                              a relative one is under /sdcard/Download/amphora-test/.
#   run.sh end                 end the running session
#   run.sh remove <exe>        take the game out of the library, with its prefix and settings
#   run.sh wait-line <file> <regex> [seconds]
#                              wait until a file in the app's data directory has a line
#                              matching <regex> (default 30 s); fails when it does not
#   run.sh wait-any <directory> <glob> [seconds]
#                              wait until a file matching <glob> is in a directory on shared
#                              storage, then print its name and content
#   run.sh wait-log <regex> [seconds]
#                              wait for a line in the system log since the last start
#   run.sh wait-exit [seconds] wait until the session is gone by itself (its program ended)
#   run.sh cat <file>          print a file in the app's data directory
#   run.sh log [lines]         tail of the newest session log (without the environment)
#   run.sh shot <file.png>     screenshot
#   run.sh drawn <file.png>    whether a screenshot shows AIO's cube: it must be of the
#                              session's desktop, with AIO's window on it, and something
#                              drawn over at least 10% of the window's clear color
#
# A session needs the screen: `start` wakes the device and leaves the lock screen
# (no PIN). ANDROID_SERIAL picks the device (default: the Y700).
set -uo pipefail
S="${ANDROID_SERIAL:-HA262AAH}"
PKG=app.amphora
ROOT=/sdcard/Download/amphora-test
sh() { adb -s "$S" shell "$@"; }
# exe_path <exe>: absolute. /sdcard or /storage/emulated/0 does not matter: the library
# goes by the file, not by how its path is spelled.
exe_path() { case "$1" in /*) echo "$1" ;; *) echo "$ROOT/$1" ;; esac; }

# poll <seconds> <device command that succeeds when done>
poll() {
  sh "i=0; while [ \$i -lt $(($1 * 5)) ]; do if $2; then exit 0; fi; sleep 0.2; i=\$((i+1)); done; exit 1"
}

case "${1:-}" in
  start)
    exe="$(exe_path "${2:?run.sh start <exe>}")"
    set_extra="$(IFS='|'; echo "${*:4}")"
    sh 'input keyevent KEYCODE_WAKEUP
        if dumpsys window | grep -q "isKeyguardShowing=true"; then
          wm dismiss-keyguard; sleep 0.3; input swipe 950 1500 950 300 150; sleep 0.7
        fi' 2>/dev/null
    adb -s "$S" logcat -c
    # single quotes for the device's shell; an argument with one in it is not supported
    sh "am start -n $PKG/.debug.RunActivity --es exe '$exe' --es args '${3:-}' --es set '$set_extra'" >/dev/null
    if ! poll 60 "logcat -d -s AmphoraRun | grep -q -e started -e failed"; then
      echo "run.sh: the app did not answer (is the debug build installed?)" >&2; exit 1
    fi
    # the first start on a runtime builds the prefix template, hence the long limit
    line="$(sh "logcat -d -s AmphoraRun" | grep -e started -e failed | tail -n 1 | sed 's/.*AmphoraRun: //')"
    echo "$line"
    case "$line" in started*) ;; *) exit 1 ;; esac ;;
  end)
    adb -s "$S" logcat -c
    sh "am start -n $PKG/.debug.RunActivity --es end 1" >/dev/null
    poll 20 "logcat -d -s AmphoraRun | grep -q ended" || { echo "run.sh: the session did not end" >&2; exit 1; } ;;
  remove)
    adb -s "$S" logcat -c
    sh "am start -n $PKG/.debug.RunActivity --es remove '$(exe_path "${2:?run.sh remove <exe>}")'" >/dev/null
    poll 20 "logcat -d -s AmphoraRun | grep -q -e removed -e failed" || { echo "run.sh: the app did not answer" >&2; exit 1; }
    line="$(sh "logcat -d -s AmphoraRun" | grep -e removed -e failed | tail -n 1 | sed 's/.*AmphoraRun: //')"
    echo "$line"
    case "$line" in removed*) ;; *) exit 1 ;; esac ;;
  wait-line)
    poll "${4:-30}" "run-as $PKG grep -q -E '${3:?regex}' '${2:?file}' 2>/dev/null" ;;
  wait-any)
    poll "${4:-30}" "ls '${2:?directory}'/${3:?glob} >/dev/null 2>&1" || exit 1
    sh "cd '$2' && for f in $3; do echo \"\$f: \$(cat \"\$f\")\"; done" ;;
  wait-log)
    poll "${3:-30}" "logcat -d | grep -q -E '${2:?regex}'" ;;
  wait-exit)
    poll "${2:-15}" "! pidof $PKG:wine >/dev/null" ;;
  cat) sh "run-as $PKG cat '${2:?file}'" ;;
  log) sh "run-as $PKG sh -c 'cd files/amphora/logs; f=\$(ls | tail -1); echo \$f; grep -v \"amphora: env\" \$f | tail -${2:-40}'" ;;
  shot) adb -s "$S" exec-out screencap -p > "${2:?file.png}" ;;
  drawn)
    # Fast native decode via sips (macOS) or Pillow when available; pure-Python PNG fallback
    # keeps Linux cloud CI dependency-free while staying fast on high-res Y700 screenshots.
    python3 - "${2:?file.png}" <<'PY'
import os, shutil, struct, subprocess, sys, tempfile, zlib

path = sys.argv[1]
pixels = None

if shutil.which("sips"):
    fd, bmp = tempfile.mkstemp(prefix="amphora-shot-", suffix=".bmp")
    os.close(fd)
    try:
        subprocess.run(["sips", "-Z", "400", "-s", "format", "bmp", path, "--out", bmp],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        data = open(bmp, "rb").read()
        offset, = struct.unpack_from("<I", data, 10)
        bw, bh, _, bits = struct.unpack_from("<iiHH", data, 18)
        step, bh = bits // 8, abs(bh)
        row = (bw * step + 3) & ~3
        pixels = [
            [(line[x + 2], line[x + 1], line[x]) for x in range(0, bw * step, step)]
            for line in (data[offset + y * row: offset + (y + 1) * row] for y in range(bh))
        ]
    except Exception:
        pixels = None
    finally:
        if os.path.exists(bmp):
            os.unlink(bmp)

if pixels is None:
    try:
        from PIL import Image
        im = Image.open(path).convert("RGB")
        im.thumbnail((400, 400))
        pw, ph = im.size
        flat = list(im.getdata())
        pixels = [flat[y * pw: (y + 1) * pw] for y in range(ph)]
    except Exception:
        pixels = None

if pixels is None:
    raw = open(path, "rb").read()
    if raw[:8] != b"\x89PNG\r\n\x1a\n":
        print("not a PNG screenshot")
        sys.exit(1)

    pos = 8
    width = height = bit_depth = color_type = 0
    idat = bytearray()
    while pos < len(raw):
        length, ctype = struct.unpack_from(">I4s", raw, pos)
        data = raw[pos + 8: pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, comp, filt, interlace = struct.unpack(">IIBBBBB", data)
            if bit_depth != 8 or color_type not in (2, 6) or comp != 0 or filt != 0 or interlace != 0:
                print(f"unsupported PNG format depth={bit_depth} color={color_type} interlace={interlace}")
                sys.exit(1)
        elif ctype == b"IDAT":
            idat.extend(data)
        elif ctype == b"IEND":
            break

    bpp = 3 if color_type == 2 else 4
    stride = width * bpp
    decompressed = zlib.decompress(bytes(idat))

    sample = max(1, max(width, height) // 400)
    pixels = []
    prev = bytearray(stride)
    mv = memoryview(decompressed)
    off = 0
    for y in range(height):
        ftype = mv[off]
        row = bytearray(mv[off + 1: off + 1 + stride])
        off += 1 + stride
        if ftype == 1:
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 0xFF
        elif ftype == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif ftype == 3:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 0xFF
        elif ftype != 0:
            print(f"unsupported PNG filter {ftype}")
            sys.exit(1)
        if y % sample == 0:
            pixels.append([(row[x], row[x + 1], row[x + 2]) for x in range(0, stride, bpp * sample)])
        prev = row

h, w = len(pixels), len(pixels[0])
near = lambda p, q, by: all(abs(a - b) <= by for a, b in zip(p, q))
# Wine's desktop color: a lot of it says this is the session, not one of the app's screens
# or the launcher's wallpaper (which is colorful enough to pass for anything).
desktop = sum(near(p, (37, 111, 149), 9) for line in pixels for p in line)
if 100.0 * desktop / (w * h) < 30.0:
    print(f"not the session's desktop (its color covers {100.0 * desktop / (w * h):.1f}% of the screen)")
    sys.exit(1)
# AIO's window is where its clear color is: (26, 26, 31) behind the Direct3D cubes,
# (51, 51, 51) behind the Vulkan one.
clear = [[near(p, (26, 26, 31), 4) or near(p, (51, 51, 51), 4) for p in line] for line in pixels]
rows = [y for y in range(h) if sum(clear[y]) >= w // 20]
columns = [x for x in range(w) if sum(clear[y][x] for y in range(h)) >= h // 20]
if not rows or not columns:
    print("no AIO window on the desktop")
    sys.exit(1)
# The cube is what is in there besides the clear color: saturated faces (Direct3D) or gray
# ones with a teal logo (Vulkan). Not the frame rate's black box, nor the light result
# dialog and its blue title bar when the run is already over.
cube = area = 0
for y in range(rows[0], rows[-1] + 1):
    for x in range(columns[0], columns[-1] + 1):
        area += 1
        r, g, b = pixels[y][x]
        cube += not (clear[y][x] or max(r, g, b) < 60 or min(r, g, b) > 190 or near((r, g, b), (51, 153, 255), 30))
share = 100.0 * cube / area
print(f"the cube covers {share:.0f}% of AIO's window")
sys.exit(0 if share >= 10.0 else 1)
PY
    ;;
  *) sed -n '2,31p' "$0" >&2; exit 2 ;;
esac
