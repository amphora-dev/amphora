#!/usr/bin/env python3
"""Unit and stdio protocol tests for tools/mcp/amphora_mcp.py."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import amphora_mcp as mcp  # noqa: E402


SAMPLE_TELEMETRY = """=== TELEMETRY: sample_vulkan_test ===
WINE_VULKAN_LAYER=wine-vulkan#1001
--- SURFACEFLINGER HWC & FORMAT ---
 wine-vulkan#1001
           8 |            0 |            0 |     DEVICE |     ROT_90 |   97    0 1807 3040 |    0.0    0.0 1280.0  720.0 | 120.00
      forceClientComposition=false clearClientTarget=true
layer: 1 name: AHardwareBuffer pid [42] z: 0 composition: 2/2 format: RGBA_8888_UBWC
|   0 |           SDE | Rot-inl-1 |  133 | 1280 x  720 |           RGBA_8888_UBWC |
+ name:AHardwareBuffer pid [42], id:1, size:3624.00KiB, w/h:1280x720, compressed: true
--- SURFACEFLINGER LATENCY ---
LATENCY_LAYER: wine-vulkan#1001
8333333
1000000000	1000000000	1000000000
1008333333	1008333333	1008333333
1016666666	1016666666	1016666666
1025000000	1025000000	1025000000
1033333333	1033333333	1033333333
--- ADRENO 830 KGSL GPU (read-only su) ---
kgsl/gpuclk=832000000
kgsl/max_gpuclk=1100000000
kgsl/gpu_busy_percentage=56 %
kgsl/temp=71800
--- THERMAL ZONES (read-only su) ---
  cpu-1-1-0=82000
  quiet-therm=37100
  battery=30700
--- PROC STATUS & SMAPS_ROLLUP PSS (read-only su) ---
Name:\tsamplegame.exe
VmRSS:\t  446492 kB
Pss:              414360 kB
--- AUDIOFLINGER ---
            608    yes   42/  10377   20889    2599 A  0x000 00000005 00000003  48000  3   e  2   -41     0     0     0          -41      false 001E9D80   2886    2886 A         0        0      false        false  122.71 t
"""


class AmphoraMcpTest(unittest.TestCase):
    def test_audit_recipe_catalog_passes_on_repo(self) -> None:
        res = mcp.tool_audit_recipe_catalog({})
        self.assertEqual(res["status"], "PASS", msg=f"Unexpected issues: {res['issues']}")
        self.assertTrue(res["fex_default_elision_intact"])
        self.assertGreaterEqual(res["catalog_setting_count"], 25)
        self.assertEqual(res["banned_pattern_hits"], [])
        self.assertEqual(res["i18n_parity"]["sdk"]["missing_in_zh"], [])

    def test_inspect_pe_binary_on_fextest_fixtures(self) -> None:
        res64 = mcp.tool_inspect_pe_binary({"path": "tools/fextest/hello64.exe"})
        self.assertEqual(res64["pe_format"], "PE32+")
        self.assertIn("x86_64", res64["architecture"])
        self.assertEqual(len(res64["sha256"]), 64)
        self.assertIn("KERNEL32.dll", res64["imported_dlls"])

        res32 = mcp.tool_inspect_pe_binary({"path": "tools/fextest/hello32.exe"})
        self.assertEqual(res32["pe_format"], "PE32")
        self.assertIn("32-bit", res32["architecture"])
        self.assertIn("KERNEL32.dll", res32["imported_dlls"])

    def test_analyze_telemetry_capture(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "capture.txt"
            p.write_text(SAMPLE_TELEMETRY, encoding="utf-8")
            res = mcp.tool_analyze_telemetry_capture({"path": str(p)})
        self.assertEqual(res["verdict"], "HEALTHY")
        self.assertEqual(res["hwc"]["composition_type"], "DEVICE")
        self.assertTrue(res["hwc"]["ubwc_compressed"])
        self.assertTrue(res["hwc"]["inline_sde_rotator"])
        self.assertAlmostEqual(res["frame_pacing"]["avg_fps"], 120.0, delta=0.2)
        self.assertEqual(res["gpu_kgsl"]["busy_pct"], 56)
        self.assertEqual(res["audio_active_tracks"][0]["underruns"], 0)

    def test_analyze_telemetry_flags_thermal_spike(self) -> None:
        hot_capture = SAMPLE_TELEMETRY.replace("cpu-1-1-0=82000", "cpu-1-1-0=104600")
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "hot_capture.txt"
            p.write_text(hot_capture, encoding="utf-8")
            res = mcp.tool_analyze_telemetry_capture({"path": str(p)})
        self.assertEqual(res["verdict"], "ATTENTION")
        self.assertAlmostEqual(res["thermals"]["max_cpu_c"], 104.6, delta=0.05)
        self.assertTrue(any("104.6" in a and "thermal" in a.lower() for a in res["anomalies"]))

    def test_inspect_tracking_evidence(self) -> None:
        res = mcp.tool_inspect_tracking_evidence({})
        self.assertTrue(res["pinned_recipe_id"].startswith("2026."))
        self.assertGreater(res["runtime"]["files"], 1000)

    def test_stdio_jsonrpc_roundtrip(self) -> None:
        script = str(Path(__file__).resolve().parent / "amphora_mcp.py")
        requests = [
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2024-11-05"}},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
            {
                "jsonrpc": "2.0",
                "id": 3,
                "method": "tools/call",
                "params": {"name": "inspect_pe_binary", "arguments": {"path": "tools/fextest/hello64.exe"}},
            },
        ]
        stdin_payload = "\n".join(json.dumps(r) for r in requests) + "\n"
        proc = subprocess.run(
            [sys.executable, script],
            input=stdin_payload,
            capture_output=True,
            text=True,
            timeout=10,
            check=True,
        )
        responses = [json.loads(line) for line in proc.stdout.splitlines() if line.strip()]
        self.assertEqual(len(responses), 3)
        self.assertEqual(responses[0]["result"]["serverInfo"]["name"], "amphora-inspector")
        tool_names = [t["name"] for t in responses[1]["result"]["tools"]]
        self.assertIn("audit_recipe_catalog", tool_names)
        self.assertIn("inspect_pe_binary", tool_names)
        self.assertIn("analyze_telemetry_capture", tool_names)
        call_data = json.loads(responses[2]["result"]["content"][0]["text"])
        self.assertEqual(call_data["pe_format"], "PE32+")


if __name__ == "__main__":
    unittest.main()
