#!/usr/bin/env bash
# The device tests, one line each, as fast as the programs themselves allow
# (run.sh starts sessions directly and waits for results, not for a clock).
#
#   smoke.sh            the quick set: x86 translation (hello64, hello32), Vulkan off screen
#                       on the three architectures, one Direct3D back end per bitness
#                       (64-bit dx11, 32-bit dx9), each with a look at the picture
#   smoke.sh full       everything: quick + all AIO back ends (vk, gl, dx7-dx12 x 64/32) +
#                       presentwait64/32, audio64/32, media64/32, tls64/32, dns64/32, input64/32,
#                       font (zh_CN + CJK), cow (D13), maps (H6), winver, fsyncstress (D16), p0test (ARM64EC P0),
#                       crash64/32 (unhandled SEH -> winedbg --auto exits cleanly)
#   smoke.sh <name>...  only these: hello64 hello32 vk-arm64 vk-x64 vk-x86 presentwait64 presentwait32
#                       aio64-<api> aio32-<api> audio64 audio32 media64 media32 tls64 tls32 dns64 dns32
#                       input64 input32 font cow maps winver fsyncstress p0test crash64 crash32
#
# AIO runs for BENCH seconds (default 2: enough to see that it draws; the frame
# rate of such a short run is not a benchmark, use aio.sh for numbers).
# The test programs are expected under /sdcard/Download/amphora-test/ (tools/README.md).
# Exit status: the number of failed tests.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
RUN="$HERE/run.sh"
BENCH="${BENCH:-2}"
LOG='Z:\data\user\0\app.amphora\cache\smoke.log'
AIO_RESULTS='/sdcard/Download/amphora-test/aio/AIO Results/Benchmark'
S="${ANDROID_SERIAL:-HA262AAH}"
failed=0

# report <name> <started at, seconds> <ok|fail> <detail>
report() {
  printf '%-4s %-12s %5.1fs  %s\n' "$([ "$3" = ok ] && echo PASS || echo FAIL)" "$1" \
    "$(python3 -c "import time; print(time.time() - $2)")" "$4"
  [ "$3" = ok ] || failed=$((failed + 1))
}
now() { python3 -c 'import time; print(time.time())'; }

# A program that writes its own report (--log) and ends it with a verdict line. With a
# fourth argument the program is one that exits by itself, and the session must end with
# it: a translator that hangs while the process terminates fails here.
# Any extra arguments ($5...) are passed as per-game setting=value overrides to run.sh.
program() {
  local name="$1" exe="$2" args="$3" exits="${4:-}" verdict t0 out
  shift 4 2>/dev/null || shift $#
  t0="$(now)"
  adb -s "$S" shell "run-as app.amphora rm -f cache/smoke.log"
  if ! out="$("$RUN" start "$exe" "$args --log $LOG" "$@" 2>&1)"; then report "$name" "$t0" fail "$out"; return; fi
  if "$RUN" wait-line cache/smoke.log '^(RESULT (PASS|FAIL)|PASS \(|FAIL \(|PASSED|FAILED)' 45; then
    verdict="$("$RUN" cat cache/smoke.log | tr -d '\r' | grep -E '^(RESULT (PASS|FAIL)|PASS \(|FAIL \(|PASSED|FAILED)' | tail -n 1)"
    case "$verdict" in
      PASS*|"RESULT PASS"*)
        if [ -z "$exits" ]; then report "$name" "$t0" ok "$verdict"
        elif "$RUN" wait-exit 15; then report "$name" "$t0" ok "$verdict, exited by itself"
        else
          adb -s "$S" shell 'run-as app.amphora sh -c "
            for p in /proc/[0-9]*; do
              [ -r \"\$p/cmdline\" ] || continue
              c=\$(tr \"\\000\" \" \" < \"\$p/cmdline\" 2>/dev/null || true)
              case \"\$c\" in *.exe*|*wineserver*|*amphora:wine*)
                pid=\${p#/proc/}
                echo \"PID \$pid: \$c\"
                for t in \"\$p\"/task/*; do
                  tid=\${t##*/}
                  comm=\$(cat \"\$t/comm\" 2>/dev/null || true)
                  wchan=\$(cat \"\$t/wchan\" 2>/dev/null || true)
                  echo \"  tid=\$tid comm=\$comm wchan=\$wchan\"
                done
              ;; esac
            done
          "' 2>/dev/null | tr -d '\000\r' > "/tmp/smoke-fail-${name}.log" || true
          local stuck_pid
          stuck_pid="$(grep -a '^PID ' "/tmp/smoke-fail-${name}.log" | grep -v 'explorer\.exe' | grep -m1 "$(basename "$exe")" | awk '{print $2}' | tr -d ':')"
          if [ -n "$stuck_pid" ]; then
            echo "=== debuggerd -b $stuck_pid ===" >> "/tmp/smoke-fail-${name}.log"
            adb -s "$S" shell "su 0 debuggerd -b $stuck_pid 2>&1 || debuggerd -b $stuck_pid 2>&1" | tr -d '\r' >> "/tmp/smoke-fail-${name}.log" || true
          fi
          report "$name" "$t0" fail "$verdict, but the process did not exit within 15 s"
        fi ;;
      *) report "$name" "$t0" fail "$verdict" ;;
    esac
  else
    local tail_log
    tail_log="$("$RUN" cat cache/smoke.log 2>/dev/null | tr -d '\r' | tail -n 3 | tr '\n' '|' | sed 's/|$//')"
    adb -s "$S" logcat -d -v time 2>/dev/null \
      | grep -E 'DEBUG|FATAL|AndroidRuntime|tombstone|SIGSEGV|SIGABRT|wineandroid|wine:|Amphora|libc|FEX' \
      | grep -v -E '(dequeue|queue)Buffer_ioctl' \
      | tail -n 200 > "/tmp/smoke-fail-${name}.log" || true
    report "$name" "$t0" fail "no verdict; ${tail_log:-empty smoke.log}; $("$RUN" log 3 | tail -n 1)"
  fi
  "$RUN" end
}

# D13 thin-prefix copy-on-write: link C:\cowtest\*.txt to a real 0444 file inside
# WINE_COW_STORE (the installed runtime), run cowtest64.exe, and verify both that
# the store file is byte-for-byte untouched and every mutated entry became a real file.
cow() {
  local t0 out pfx rt_file rt_name hash0 hash1 mode0 mode1 verdict log_body check_err="" note=""
  t0="$(now)"
  rt_file="$(adb -s "$S" shell 'run-as app.amphora sh -c "ls /data/user/0/app.amphora/files/amphora/runtimes/*/amphora-runtime.json | head -n 1"' | tr -d '\r')"
  if [ -z "$rt_file" ]; then report cow "$t0" fail "no installed runtime manifest found"; return; fi
  rt_name="$(basename "$(dirname "$rt_file")")"
  pfx="$(adb -s "$S" shell 'run-as app.amphora cat files/amphora/library.json 2>/dev/null' | python3 -c '
import json, sys
try:
    data = json.load(sys.stdin)
    for g in data.get("games", []):
        if g.get("exePath", "").endswith("/cow/cowtest64.exe"):
            print(g.get("prefixId", g.get("id", "")))
            break
except Exception:
    pass
')"
  if [ -z "$pfx" ] ||
     ! adb -s "$S" shell "run-as app.amphora test -d 'files/amphora/prefixes/$pfx/drive_c'" ||
     ! adb -s "$S" shell "run-as app.amphora grep -q '\"$rt_name\"' 'files/amphora/prefixes/$pfx/.amphora/prefix.json' 2>/dev/null"; then
    # Prime once so the game is registered and its thin prefix matches the current runtime
    # (otherwise starting cowtest64 rebuilds the prefix from the new template and wipes cowtest/).
    "$RUN" start cow/cowtest64.exe "--log $LOG" >/dev/null 2>&1 || { report cow "$t0" fail "failed to prime cowtest prefix"; return; }
    "$RUN" wait-exit 20 || "$RUN" end >/dev/null 2>&1 || true
    pfx="$(adb -s "$S" shell 'run-as app.amphora cat files/amphora/library.json 2>/dev/null' | python3 -c '
import json, sys
for g in json.load(sys.stdin).get("games", []):
    if g.get("exePath", "").endswith("/cow/cowtest64.exe"):
        print(g.get("prefixId", g.get("id", "")))
        break
')"
  fi
  if [ -z "$pfx" ]; then report cow "$t0" fail "could not locate cowtest prefix id"; return; fi

  hash0="$(adb -s "$S" shell "run-as app.amphora sha256sum '$rt_file'" | awk '{print $1}')"
  mode0="$(adb -s "$S" shell "run-as app.amphora stat -c '%a' '$rt_file'" | tr -d '\r')"
  adb -s "$S" shell "run-as app.amphora sh -eu -c '
    d=\"files/amphora/prefixes/$pfx/drive_c/cowtest\"
    rm -rf \"\$d\" && mkdir -p \"\$d\"
    for n in read delete move create_always truncate overwrite attrib map replace_dst; do
      ln -s \"$rt_file\" \"\$d/\$n.txt\"
    done
    rm -f cache/smoke.log
  '"

  if ! out="$("$RUN" start cow/cowtest64.exe "${COW_ARGS:---expect-replace} --log $LOG" 2>&1)"; then report cow "$t0" fail "$out"; return; fi
  if ! "$RUN" wait-line cache/smoke.log '^RESULT (PASS|FAIL)' 30; then
    report cow "$t0" fail "no verdict; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  log_body="$("$RUN" cat cache/smoke.log | tr -d '\r')"
  verdict="$(printf '%s\n' "$log_body" | grep -E '^RESULT (PASS|FAIL)' | tail -n 1)"
  "$RUN" wait-exit 15 || true
  "$RUN" end

  hash1="$(adb -s "$S" shell "run-as app.amphora sha256sum '$rt_file'" | awk '{print $1}')"
  mode1="$(adb -s "$S" shell "run-as app.amphora stat -c '%a' '$rt_file'" | tr -d '\r')"
  [ "$hash0" = "$hash1" ] || check_err="store hash mutated! "
  [ "$mode0" = "$mode1" ] || check_err="${check_err}store mode changed $mode0->$mode1! "
  check_err="${check_err}$(adb -s "$S" shell "run-as app.amphora sh -c '
    d=\"files/amphora/prefixes/$pfx/drive_c/cowtest\"
    [ -L \"\$d/read.txt\" ] || printf \"read-not-link \"
    [ ! -e \"\$d/delete.txt\" ] && [ ! -L \"\$d/delete.txt\" ] || printf \"delete-remains \"
    [ ! -e \"\$d/move.txt\" ] && [ ! -L \"\$d/move.txt\" ] || printf \"move-src-remains \"
    for n in moved create_always truncate overwrite attrib map; do
      if [ ! -f \"\$d/\$n.txt\" ] || [ -L \"\$d/\$n.txt\" ]; then printf \"%s-not-real \" \"\$n\"; fi
    done
  '" | tr -d '\r')"
  if printf '%s\n' "$log_body" | grep -q 'MoveFileEx_REPLACE.*XFAIL'; then
    note=", MoveFileEx_REPLACE XFAIL (known server/fd.c:3109)"
  else
    check_err="${check_err}$(adb -s "$S" shell "run-as app.amphora sh -c '
      f=\"files/amphora/prefixes/$pfx/drive_c/cowtest/replace_dst.txt\"
      [ -f \"\$f\" ] && [ ! -L \"\$f\" ] || printf \"replace_dst-not-real \"
    '" | tr -d '\r')"
  fi

  if [[ "$verdict" == "RESULT PASS"* ]] && [ -z "$check_err" ]; then
    report cow "$t0" ok "$verdict, store 0$mode1 untouched${note}"
  else
    local failed_lines
    failed_lines="$(printf '%s\n' "$log_body" | grep 'FAILED' | tr '\n' ';' | sed 's/;$/ /')"
    report cow "$t0" fail "$verdict ${failed_lines}${check_err}"
  fi
}

# H6 runtime process cleanliness: verify Wine processes map libnativewindow.so and
# libaaudio.so without pulling libandroid.so / libandroid_runtime.so into non-JVM processes.
maps_check() {
  local t0 out bad good
  t0="$(now)"
  if ! out="$("$RUN" start audio/audiotest64.exe "--hold --seconds 4 --log $LOG" 2>&1)"; then
    report maps "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-line cache/smoke.log '^PASS enum:' 20; then
    report maps "$t0" fail "audiotest did not start; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  sleep 0.5
  out="$(adb -s "$S" shell 'run-as app.amphora sh -c "
    pids=\"\"
    for p in /proc/[0-9]*; do
      [ -r \"\$p/cmdline\" ] || continue
      cmd=\$(tr \"\\0\" \" \" < \"\$p/cmdline\" 2>/dev/null || true)
      case \"\$cmd\" in
        *audiotest64.exe*|*explorer.exe*) pids=\"\$pids \${p#/proc/}\" ;;
      esac
    done
    [ -n \"\$pids\" ] || { echo NO_WINE_PIDS; exit 0; }
    for pid in \$pids; do
      grep -oE \"lib(android|android_runtime|nativewindow|aaudio|freetype)\\.so\" \"/proc/\$pid/maps\" 2>/dev/null | sort -u
    done | sort -u
  "' | tr -d '\r')"
  "$RUN" end
  bad="$(printf '%s\n' "$out" | grep -E '^(libandroid\.so|libandroid_runtime\.so)$' || true)"
  good="$(printf '%s\n' "$out" | grep -E '^(libnativewindow\.so|libaaudio\.so)$' | tr '\n' ',' | sed 's/,$//')"
  if echo "$out" | grep -q 'NO_WINE_PIDS'; then
    report maps "$t0" fail "could not find live Wine processes"
  elif [ -n "$bad" ]; then
    report maps "$t0" fail "forbidden system libs mapped: $(echo "$bad" | tr '\n' ' ')"
  elif [ -z "$good" ]; then
    report maps "$t0" fail "expected native libs not found in maps"
  else
    report maps "$t0" ok "0 libandroid.so; mapped: $good"
  fi
}

# End-to-end input verification: virtual gamepad hotplug (memfd+eventfd -> winebus ->
# XInput + DirectInput 8), non-blocking rumble back to host, ClipCursor pointer capture,
# relative mouse WM_INPUT (RIM_TYPEMOUSE), and hotplug removal. Driven by PHASE_* handshakes.
input_test() {
  local name="$1" bits="$2" t0 out verdict log_body host_log extra_err=""
  local recv="app.amphora/app.amphora.sdk.internal.session.DebugInputReceiver"
  t0="$(now)"
  adb -s "$S" shell "run-as app.amphora rm -f cache/smoke.log"
  if ! out="$("$RUN" start "input/inputtest${bits}.exe" "--log $LOG" 2>&1)"; then
    report "$name" "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_READY_GAMEPAD' 30; then
    report "$name" "$t0" fail "no PHASE_READY_GAMEPAD; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  adb -s "$S" shell am broadcast -n "$recv" --es cmd gp_connect --ei id 9001 --es name '"Amphora Testpad"' --ez rumble true >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_GAMEPAD_CONNECTED' 20; then
    report "$name" "$t0" fail "gamepad did not connect; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  # buttons = A(1) | RB(32) | START(128) = 161; hat=(1,-1) -> UP+RIGHT; lt=16448 (~128/255), rt=25700 (~200/255)
  adb -s "$S" shell am broadcast -n "$recv" --es cmd gp_state --ei id 9001 \
    --ei buttons 161 --ei lx 16384 --ei ly 32767 --ei rx -16384 --ei ry -32768 \
    --ei lt 16448 --ei rt 25700 --ei hat_x 1 --ei hat_y -1 >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_READY_MOUSE' 20; then
    report "$name" "$t0" fail "no PHASE_READY_MOUSE; $("$RUN" cat cache/smoke.log | tail -n 3 | tr '\n' ';')"; "$RUN" end; return
  fi
  adb -s "$S" shell am broadcast -n "$recv" --es cmd mouse_rel --ei dx 42 --ei dy -17 >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^PHASE_READY_DISCONNECT' 20; then
    report "$name" "$t0" fail "no PHASE_READY_DISCONNECT; $("$RUN" cat cache/smoke.log | tail -n 3 | tr '\n' ';')"; "$RUN" end; return
  fi
  adb -s "$S" shell am broadcast -n "$recv" --es cmd gp_disconnect --ei id 9001 >/dev/null
  if ! "$RUN" wait-line cache/smoke.log '^RESULT (PASS|FAIL)' 20; then
    report "$name" "$t0" fail "no verdict; $("$RUN" cat cache/smoke.log | tail -n 3 | tr '\n' ';')"; "$RUN" end; return
  fi
  log_body="$("$RUN" cat cache/smoke.log | tr -d '\r')"
  verdict="$(printf '%s\n' "$log_body" | grep -E '^RESULT (PASS|FAIL)' | tail -n 1)"
  "$RUN" wait-exit 15 || true
  host_log="$("$RUN" log 200 | tr -d '\r')"
  "$RUN" end

  printf '%s\n' "$host_log" | grep -q 'amphora: gamepad rumble id=9001 low=40000 high=20000' || extra_err="${extra_err}no-rumble-start "
  printf '%s\n' "$host_log" | grep -q 'amphora: gamepad rumble id=9001 low=0 high=0' || extra_err="${extra_err}no-rumble-stop "
  printf '%s\n' "$host_log" | grep -q 'amphora: pointer capture=true' || extra_err="${extra_err}no-capture-on "
  printf '%s\n' "$host_log" | grep -q 'amphora: pointer capture=false' || extra_err="${extra_err}no-capture-off "

  if [[ "$verdict" == "RESULT PASS"* ]] && [ -z "$extra_err" ]; then
    report "$name" "$t0" ok "$verdict (xinput+dinput8+rumble+capture+rawinput+hotplug)"
  else
    local failed_lines
    failed_lines="$(printf '%s\n' "$log_body" | grep '^FAIL ' | tr '\n' ';')"
    report "$name" "$t0" fail "$verdict ${failed_lines}${extra_err}"
  fi
}

# Windows version switching: win10 -> win7 -> win10 via headless winecfg /v before launch.
winver() {
  local t0 out pfx stamp
  t0="$(now)"
  if ! out="$("$RUN" start x86/hello64.exe "-q" wine.windowsVersion=win7 2>&1)"; then
    report winver "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-exit 45; then
    report winver "$t0" fail "hello64 (win7) did not exit within 45 s"; "$RUN" end; return
  fi
  "$RUN" end
  pfx="$(adb -s "$S" shell "run-as app.amphora sh -c 'cd files/amphora/logs; f=\$(ls | tail -1); head -n 20 \"\$f\"'" | sed -n 's/^amphora: prefix //p' | head -n1)"
  stamp="$(adb -s "$S" shell "run-as app.amphora cat '$pfx/.amphora/winver'" 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$stamp" != "win7" ] ||
     ! adb -s "$S" shell "run-as app.amphora grep -q '\"CurrentBuildNumber\"=\"7601\"' '$pfx/system.reg'" 2>/dev/null; then
    report winver "$t0" fail "win7 not applied (stamp=$stamp)"; return
  fi
  if ! out="$("$RUN" start x86/hello64.exe "-q" wine.windowsVersion=win10 2>&1)"; then
    report winver "$t0" fail "$out"; return
  fi
  if ! "$RUN" wait-exit 45; then
    report winver "$t0" fail "hello64 (win10) did not exit within 45 s"; "$RUN" end; return
  fi
  "$RUN" end
  stamp="$(adb -s "$S" shell "run-as app.amphora cat '$pfx/.amphora/winver'" 2>/dev/null | tr -d '\r\n' || true)"
  if [ "$stamp" != "win10" ] ||
     ! adb -s "$S" shell "run-as app.amphora grep -q '\"CurrentBuildNumber\"=\"19045\"' '$pfx/system.reg'" 2>/dev/null; then
    report winver "$t0" fail "win10 reset not applied (stamp=$stamp)"; return
  fi
  report winver "$t0" ok "win7 (6.1/7601) -> win10 (6.3/19045) verified"
}

# One AIO back end: it must create a swapchain, draw the cube, write a result, and exit.
aio() {
  local name="$1" bits="$2" api="$3" t0 out shot result drawn=""
  local -a extra_args=(display.frameRate=game)
  if [ -n "${AIO_EXTRA_ENV:-}" ]; then extra_args+=("wine.env=${AIO_EXTRA_ENV}"); fi
  t0="$(now)"
  shot="/tmp/smoke-$name.png"
  adb -s "$S" shell "rm -rf '$AIO_RESULTS'"
  if ! out="$("$RUN" start "aio/AIO-Graphics-Test-${bits}bit.exe" "--cube $api --no-menu --bench $BENCH --autoclose 1" \
      "${extra_args[@]}" 2>&1)"; then report "$name" "$t0" fail "$out"; return; fi
  if ! "$RUN" wait-log 'wineandroid.drv: handle_create' 30; then
    report "$name" "$t0" fail "no swapchain; $("$RUN" log 3 | tail -n 1)"; "$RUN" end; return
  fi
  # The first frames come a moment after the swapchain (32-bit: FEX translates the renderer
  # first): look until the cube is there, for as long as the run lasts.
  local tries=0
  until "$RUN" shot "$shot" && drawn="$("$RUN" drawn "$shot")"; do
    tries=$((tries + 1))
    if ! adb -s "$S" shell "pidof app.amphora:wine" >/dev/null 2>&1; then
      report "$name" "$t0" fail "session exited before cube was drawn ($drawn), $shot"; "$RUN" end; return
    fi
    if [ "$tries" -ge $((BENCH * 2 + 4)) ]; then
      report "$name" "$t0" fail "cube not drawn ($drawn), $shot"; "$RUN" end; return
    fi
    sleep 0.3
  done
  if result="$("$RUN" wait-any "$AIO_RESULTS" '*.txt' $((BENCH + 20)))"; then
    # --autoclose dismisses the result box and the program exits with its render threads
    # still there: the session must end with it
    if "$RUN" wait-exit 15; then report "$name" "$t0" ok "${result##*: } fps avg|min|max, $drawn, exited by itself"
    else report "$name" "$t0" fail "${result##*: } fps, but the process did not exit within 15 s"
    fi
  else
    report "$name" "$t0" fail "no result file"
  fi
  "$RUN" end
}

crash_test() {
  local name="$1" exe="$2" t0 out log_text
  t0="$(now)"
  adb -s "$S" shell "run-as app.amphora rm -f cache/smoke.log"
  if ! out="$("$RUN" start "$exe" "--log $LOG" 2>&1)"; then report "$name" "$t0" fail "$out"; return; fi
  if ! "$RUN" wait-line cache/smoke.log '^CRASH_ARMED' 20; then
    report "$name" "$t0" fail "did not reach CRASH_ARMED"; "$RUN" end; return
  fi
  if ! "$RUN" wait-exit 15; then
    report "$name" "$t0" fail "winedbg hung (>15s after crash)"; "$RUN" end; return
  fi
  log_text="$("$RUN" log 120)"
  "$RUN" end
  if printf '%s\n' "$log_text" | grep -q 'starting debugger\.\.\.'; then
    report "$name" "$t0" ok "logged crash + winedbg exited cleanly"
  else
    report "$name" "$t0" fail "missing 'starting debugger...' in default WINEDEBUG log"
  fi
}

one() {
  case "$1" in
    hello64) program hello64 x86/hello64.exe -q exits ;;
    hello32) program hello32 x86/hello32.exe -q exits ;;
    vk-arm64) program vk-arm64 vk/vktest-arm64.exe "" ;;
    vk-x64) program vk-x64 vk/vktest64.exe "" ;;
    vk-x86) program vk-x86 vk/vktest32.exe "" ;;
    presentwait64) program presentwait64 vk/presentwait64.exe "" exits ;;
    presentwait32) program presentwait32 vk/presentwait32.exe "" exits ;;
    audio64) program audio64 audio/audiotest64.exe "" exits ;;
    audio32) program audio32 audio/audiotest32.exe "" exits ;;
    media64) program media64 media/mediatest64.exe "" exits ;;
    media32) program media32 media/mediatest32.exe "" exits ;;
    tls64) program tls64 tls/tlstest64.exe "${TLS_ARGS:-}" exits ;;
    tls32) program tls32 tls/tlstest32.exe "${TLS_ARGS:-}" exits ;;
    dns64) program dns64 dns/dnstest64.exe "${DNS_ARGS:-}" exits ;;
    dns32) program dns32 dns/dnstest32.exe "${DNS_ARGS:-}" exits ;;
    input64) input_test input64 64 ;;
    input32) input_test input32 32 ;;
    font) program font font/fonttest64.exe "--expect-acp 936" exits wine.locale=zh_CN ;;
    cow) cow ;;
    maps) maps_check ;;
    winver) winver ;;
    fsyncstress) program fsyncstress bench/sync/fsyncstress64.exe "" exits ;;
    p0test) program p0test bench/sync/p0test64.exe "" exits ;;
    crash64) crash_test crash64 crash/crash64.exe ;;
    crash32) crash_test crash32 crash/crash32.exe ;;
    aio64-*) aio "$1" 64 "${1#aio64-}" ;;
    aio32-*) aio "$1" 32 "${1#aio32-}" ;;
    *) echo "smoke.sh: no test \"$1\"" >&2; failed=$((failed + 1)) ;;
  esac
}

quick=(hello64 hello32 vk-arm64 vk-x64 vk-x86 aio64-dx11 aio32-dx9)
case "${1:-}" in
  "") tests=("${quick[@]}") ;;
  full)
    tests=(hello64 hello32 vk-arm64 vk-x64 vk-x86)
    for bits in 64 32; do for api in vk gl dx7 dx8 dx9 dx10 dx11 dx12; do tests+=("aio$bits-$api"); done; done
    tests+=(presentwait64 presentwait32 audio64 audio32 media64 media32 tls64 tls32 dns64 dns32 input64 input32 font cow maps winver fsyncstress p0test crash64 crash32) ;;
  -h|--help) sed -n '2,16p' "$0" >&2; exit 2 ;;
  *) tests=("$@") ;;
esac

start="$(now)"
for t in "${tests[@]}"; do one "$t"; done
printf '%d tests, %d failed, %.0f s\n' "${#tests[@]}" "$failed" "$(python3 -c "import time; print(time.time() - $start)")"
exit "$failed"
