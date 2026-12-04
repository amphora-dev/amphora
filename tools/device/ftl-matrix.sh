#!/usr/bin/env bash
# Run Amphora's Layer 1 (UI + DeviceInfo) and Layer 2 (Runtime + FEX + Turnip)
# instrumentation matrix on physical Android devices in GCP Firebase Test Lab.
#
# Usage:
#   tools/device/ftl-matrix.sh single                  # 1 physical phone: Galaxy S24 (API 34, Adreno 750)
#   tools/device/ftl-matrix.sh matrix                  # 5 physical devices across API 32-36 & phone/tablet
#   tools/device/ftl-matrix.sh --device model=pa3q,version=36
#
# Options:
#   --layer all|ui          Run Layer 1+2 (default: all) or Layer 1 UI/DeviceInfo only (ui)
#   --heaven                Also stage Unigine Heaven 4.0 (278 MB from GCS) and run DX11 3D smoke
#   --tu-debug FLAGS        Pass TU_DEBUG=<FLAGS> (comma-separated, e.g. noubwc) to Vulkan/Heaven cases
#   --fd-features SPEC      Pass FD_DEV_FEATURES=<SPEC> (e.g. enable_tp_ubwc_flag_hint=1) to Vulkan/Heaven cases
#   --turnip-so PATH        Stage a custom libvulkan_freedreno.so override onto devices (dev experiments)
#   --device SPEC           Add a gcloud --device spec (repeatable; overrides preset)
#   --project PROJECT_ID    GCP project (default: gen-lang-client-0960997960)
#   --bucket BUCKET_NAME    GCS bucket without gs:// (default: amphora-ftl-<project>)
#   --timeout DURATION      FTL test timeout (default: 15m)
#   --skip-build            Reuse existing debug + androidTest APKs
#   --out DIR               Local directory for pulled artifacts (default: build/ftl/<run-id>)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PROJECT="${FTL_PROJECT:-gen-lang-client-0960997960}"
BUCKET="${FTL_BUCKET:-amphora-ftl-${PROJECT}}"
LAYER="all"
HEAVEN=0
TU_DEBUG=""
FD_FEATURES=""
TURNIP_SO=""
TIMEOUT="15m"
SKIP_BUILD=0
OUT_DIR=""
PRESET="single"
DEVICES=()

while [ $# -gt 0 ]; do
  case "$1" in
    single|matrix) PRESET="$1"; shift ;;
    --layer) LAYER="$2"; shift 2 ;;
    --heaven) HEAVEN=1; shift ;;
    --tu-debug) TU_DEBUG="$2"; shift 2 ;;
    --fd-features) FD_FEATURES="$2"; shift 2 ;;
    --turnip-so) TURNIP_SO="$2"; shift 2 ;;
    --device) DEVICES+=("$2"); shift 2 ;;
    --project) PROJECT="$2"; shift 2 ;;
    --bucket) BUCKET="$2"; shift 2 ;;
    --timeout) TIMEOUT="$2"; shift 2 ;;
    --skip-build) SKIP_BUILD=1; shift ;;
    --out) OUT_DIR="$2"; shift 2 ;;
    -h|--help) sed -n '2,18p' "$0"; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
done

if [ "${#DEVICES[@]}" -eq 0 ]; then
  case "$PRESET" in
    single)
      DEVICES=("model=e1q,version=34,locale=en,orientation=portrait")
      ;;
    matrix)
      DEVICES=(
        "model=oriole,version=32,locale=en,orientation=portrait"
        "model=gts8uwifi,version=33,locale=en,orientation=landscape"
        "model=e1q,version=34,locale=en,orientation=portrait"
        "model=dm1q,version=35,locale=en,orientation=portrait"
        "model=pa3q,version=36,locale=en,orientation=portrait"
      )
      ;;
  esac
fi

RUN_ID="$(date +%Y%m%d-%H%M%S)-${PRESET}"
OUT_DIR="${OUT_DIR:-${ROOT}/build/ftl/${RUN_ID}}"
RESULTS_DIR="runs/${RUN_ID}"
APP_APK="${ROOT}/app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="${ROOT}/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
RECIPE_JSON="${ROOT}/sdk/src/main/assets/amphora/recipe.json"
APP_EXT_FILES="/sdcard/Android/data/app.amphora/files"

if [ "$SKIP_BUILD" -eq 0 ]; then
  echo "==> Building debug + androidTest APKs..."
  (cd "$ROOT" && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)
fi

test -f "$APP_APK" || { echo "Missing APK: $APP_APK" >&2; exit 1; }
test -f "$TEST_APK" || { echo "Missing test APK: $TEST_APK" >&2; exit 1; }

RUNTIME_NAME="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["runtime"]["name"])' "$RECIPE_JSON")"
OTHER_FILES=()

if [ "$LAYER" != "ui" ]; then
  RUNTIME_GCS="gs://${BUCKET}/assets/runtime/${RUNTIME_NAME}.tar.xz"
  if gcloud storage ls "$RUNTIME_GCS" >/dev/null 2>&1; then
    echo "==> Using pre-staged GCS runtime sideload: ${RUNTIME_GCS}"
    OTHER_FILES+=("${APP_EXT_FILES}/${RUNTIME_NAME}.tar.xz=${RUNTIME_GCS}")
  else
    echo "==> Note: ${RUNTIME_GCS} not in GCS; device will download runtime from recipe URL."
  fi

  if [ "$HEAVEN" -eq 1 ]; then
    HEAVEN_GCS="gs://${BUCKET}/assets/bench/heaven.zip"
    if gcloud storage ls "$HEAVEN_GCS" >/dev/null 2>&1; then
      echo "==> Staging Unigine Heaven 4.0 from GCS: ${HEAVEN_GCS}"
      OTHER_FILES+=("${APP_EXT_FILES}/heaven.zip=${HEAVEN_GCS}")
    else
      echo "ERROR: ${HEAVEN_GCS} not found in GCS. Upload heaven.zip first." >&2
      exit 1
    fi
  fi

  if [ -n "$TURNIP_SO" ]; then
    test -f "$TURNIP_SO" || { echo "Missing Turnip override: $TURNIP_SO" >&2; exit 1; }
    TURNIP_SHA="$(shasum -a 256 "$TURNIP_SO" | awk '{print substr($1,1,12)}')"
    TURNIP_GCS="gs://${BUCKET}/assets/tmp/ftl-turnip-${TURNIP_SHA}.so"
    if ! gcloud storage ls "$TURNIP_GCS" >/dev/null 2>&1; then
      echo "==> Uploading Turnip override to ${TURNIP_GCS}..."
      gcloud storage cp "$TURNIP_SO" "$TURNIP_GCS"
    else
      echo "==> Reusing staged Turnip override: ${TURNIP_GCS}"
    fi
    OTHER_FILES+=("${APP_EXT_FILES}/ftl-turnip.so=${TURNIP_GCS}")
  fi
fi

ENV_VARS="ftlLayer=${LAYER}"
if [ "$HEAVEN" -eq 1 ]; then
  ENV_VARS="${ENV_VARS},ftlHeaven=1"
fi
if [ -n "$TU_DEBUG" ]; then
  ENV_VARS="${ENV_VARS},ftlTuDebug=${TU_DEBUG//,/+}"
fi
if [ -n "$FD_FEATURES" ]; then
  FD_ENC="${FD_FEATURES//,/+}"
  FD_ENC="${FD_ENC//=/:}"
  ENV_VARS="${ENV_VARS},ftlFdFeatures=${FD_ENC}"
fi

CMD=(
  gcloud firebase test android run
  --project="$PROJECT"
  --type=instrumentation
  --app="$APP_APK"
  --test="$TEST_APK"
  --test-targets="class app.amphora.CloudMatrixTest"
  --results-bucket="gs://${BUCKET}"
  --results-dir="$RESULTS_DIR"
  --directories-to-pull="${APP_EXT_FILES}/ftl-out"
  --environment-variables="$ENV_VARS"
  --timeout="$TIMEOUT"
)

if [ "${#OTHER_FILES[@]}" -gt 0 ]; then
  IFS=,
  CMD+=(--other-files="${OTHER_FILES[*]}")
  unset IFS
fi

for dev in "${DEVICES[@]}"; do
  CMD+=(--device "$dev")
done

echo "==> Running Firebase Test Lab (${RUN_ID}) on ${#DEVICES[@]} device(s)..."
FTL_RC=0
"${CMD[@]}" || FTL_RC=$?

echo "==> Pulling device artifacts from gs://${BUCKET}/${RESULTS_DIR} -> ${OUT_DIR}"
mkdir -p "$OUT_DIR"
# Pull only per-device results & ftl-out artifacts (skip FTL's mirrored APKs and 82MB runtime archive).
while IFS= read -r axis_uri; do
  axis_name="$(basename "${axis_uri%/}")"
  case "$axis_name" in
    sdcard|""|*.apk) continue ;;
  esac
  axis_out="${OUT_DIR}/${axis_name}"
  mkdir -p "$axis_out"
  gcloud storage cp -r "${axis_uri}artifacts" "$axis_out/" 2>/dev/null || true
  gcloud storage cp "${axis_uri}test_result_1.xml" "${axis_uri}instrumentation.results" "$axis_out/" 2>/dev/null || true
done < <(gcloud storage ls "gs://${BUCKET}/${RESULTS_DIR}/" | grep '/$' || true)

python3 - "$OUT_DIR" <<'PY'
import glob, json, os, sys

root = sys.argv[1]
summaries = sorted(glob.glob(os.path.join(root, "**", "summary.json"), recursive=True))
devices = sorted(glob.glob(os.path.join(root, "**", "device-info.json"), recursive=True))
pngs = sorted(glob.glob(os.path.join(root, "**", "*.png"), recursive=True))

print(f"\n=== FTL Matrix Report ({len(devices)} device probe(s), {len(summaries)} summary file(s), {len(pngs)} screenshot(s)) ===")
if summaries:
    for path in summaries:
        data = json.load(open(path))
        d = data["device"]
        print(f"\nDevice: {d['manufacturer']} {d['model']} ({d['device']}) | Android {d['android']} (API {d['sdk']}) | GPU: {d.get('gpu')} | {d['displayWidth']}x{d['displayHeight']}")
        print(f"Support: {d['support']}")
        print(f"Runtime: {data['runtimeName']} | sideloaded={data['runtimeSideloaded']} | install={data['runtimeInstallMs']/1000:.1f}s | verify={data['runtimeVerifyOk']} ({data['runtimeVerifySummary']})")
        for c in data.get("cases", []):
            print(f"  [{c['status']:4s}] {c['name']:14s} {c['durationMs']/1000:5.1f}s  {c['detail']}")
elif devices:
    for path in devices:
        d = json.load(open(path))
        print(f"Device: {d['manufacturer']} {d['model']} ({d['device']}) | Android {d['android']} (API {d['sdk']}) | GPU: {d.get('gpu')} | {d['support']}")
else:
    print("No pulled summary.json or device-info.json found under", root)
PY

echo "==> Artifacts saved at: ${OUT_DIR}"
exit "$FTL_RC"
