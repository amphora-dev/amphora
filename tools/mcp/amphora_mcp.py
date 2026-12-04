#!/usr/bin/env python3
"""Amphora Inspector MCP Server (stdio JSON-RPC 2.0, pure Python stdlib).

Exposes structured Amphora engineering tools to Kiro IDE and Kiro CLI:
  - audit_recipe_catalog: validates recipe.json, SettingsCatalog/Catalog*.kt,
    fexToggle default-elision, banned anti-patterns, and EN/ZH XML parity.
  - inspect_pe_binary: parses Windows PE/COFF headers, SHA-256, and Import
    Directory Table DLLs to emit Amphora runtime/fix hints.
  - analyze_telemetry_capture: parses Android SurfaceFlinger HWC/UBWC/latency,
    Adreno KGSL GPU, thermal/power, PSS memory, and AudioFlinger captures.
  - inspect_tracking_evidence: audits recipe version alignment across
    recipe.json, READMEs, TRACKING.md, and .kiro/steering/.
  - check_android_device: optional read-only adb probe for device status and
    stray Wine process verification (gracefully handles offline laptops).
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import statistics
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

SERVER_NAME = "amphora-inspector"
SERVER_VERSION = "0.1.0"
SUPPORTED_PROTOCOLS = ("2025-03-26", "2024-11-05")
REPO_ROOT = Path(__file__).resolve().parents[2]

PE_MACHINES = {
    0x014C: "x86 (32-bit WoW64)",
    0x8664: "x86_64 (64-bit ARM64EC/FEX)",
    0xAA64: "ARM64 (native AArch64)",
    0xA641: "ARM64EC",
}

PE_SUBSYSTEMS = {
    1: "Native",
    2: "Windows GUI",
    3: "Windows CUI (Console)",
}

BANNED_PATTERNS = [
    ("DXVK_ASYNC", re.compile(r"\bDXVK_ASYNC\b")),
    ("DXVK_STATE_CACHE_PATH", re.compile(r"\bDXVK_STATE_CACHE_PATH\b")),
    ("wowbox64", re.compile(r"\bwowbox64\b", re.IGNORECASE)),
    ("libfakeinput", re.compile(r"\blibfakeinput\b", re.IGNORECASE)),
    ("force_anon=TRUE", re.compile(r"force_anon\s*=\s*TRUE")),
]

FORMAT_SPEC_RE = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]")


def _resolve_path(raw: str) -> Path:
    p = Path(raw).expanduser()
    if not p.is_absolute():
        p = (REPO_ROOT / p).resolve()
    return p


def _parse_strings_xml(path: Path, *, only_translatable: bool = False) -> dict[str, str]:
    tree = ET.parse(path)
    root = tree.getroot()
    out: dict[str, str] = {}
    for elem in root.findall("string"):
        if only_translatable and elem.attrib.get("translatable") == "false":
            continue
        name = elem.attrib.get("name")
        if name:
            out[name] = "".join(elem.itertext())
    return out


def _extract_format_specs(value: str) -> list[str]:
    specs = [m.group(0) for m in FORMAT_SPEC_RE.finditer(value) if m.group(0) != "%%"]
    return sorted(specs)


def _extract_catalog_info(repo: Path) -> dict[str, Any]:
    settings_dir = repo / "sdk/src/main/kotlin/app/amphora/sdk/settings"
    constants: dict[str, str] = {}
    sc_path = settings_dir / "SettingsCatalog.kt"
    if sc_path.is_file():
        sc_text = sc_path.read_text(encoding="utf-8")
        for m in re.finditer(r'public const val (\w+)\s*:\s*String\s*=\s*"([^"]+)"', sc_text):
            constants[m.group(1)] = m.group(2)

    setting_ids: set[str] = set()
    required_components: dict[str, list[str]] = {}
    fex_elision_ok = False

    for kt in sorted(settings_dir.glob("*.kt")):
        text = kt.read_text(encoding="utf-8")
        if kt.name == "CatalogRuntime.kt":
            fex_elision_ok = bool(re.search(r"if\s*\(\s*it\s*!=\s*default\s*\)\s*env\(", text))

        for m in re.finditer(r'\bid\s*=\s*"([^"]+)"', text):
            setting_ids.add(m.group(1))
        for m in re.finditer(r"\bid\s*=\s*SettingsCatalog\.(\w+)", text):
            if m.group(1) in constants:
                setting_ids.add(constants[m.group(1)])
        for m in re.finditer(r'fexToggle\(\s*"([^"]+)"', text):
            setting_ids.add(m.group(1))
        for m in re.finditer(r'"([A-Za-z0-9]+TSOEnabled)"\s+to\s+(?:ON|OFF)', text):
            k = m.group(1)
            setting_ids.add("fex." + k[0].lower() + k[1:])

        for m in re.finditer(r"requires\s*=\s*Component\.(\w+)", text):
            comp = m.group(1)
            required_components.setdefault(comp, []).append(kt.name)

    return {
        "setting_ids": sorted(setting_ids),
        "required_components": {k: sorted(set(v)) for k, v in sorted(required_components.items())},
        "fex_default_elision_intact": fex_elision_ok,
    }


def _extract_recipe_components(repo: Path) -> dict[str, str]:
    recipe_kt = repo / "sdk/src/main/kotlin/app/amphora/sdk/engine/Recipe.kt"
    text = recipe_kt.read_text(encoding="utf-8")
    mapping: dict[str, str] = {}
    for m in re.finditer(r'@SerialName\("([^"]+)"\)\s*(\w+)\(', text):
        mapping[m.group(2)] = m.group(1)
    return mapping


def tool_audit_recipe_catalog(_args: dict[str, Any]) -> dict[str, Any]:
    recipe_path = REPO_ROOT / "sdk/src/main/assets/amphora/recipe.json"
    recipe = json.loads(recipe_path.read_text(encoding="utf-8"))
    enum_to_serial = _extract_recipe_components(REPO_ROOT)
    catalog = _extract_catalog_info(REPO_ROOT)
    recipe_components = set(recipe.get("components", []))

    issues: list[str] = []

    missing_in_recipe: list[str] = []
    for enum_name in catalog["required_components"]:
        serial = enum_to_serial.get(enum_name)
        if not serial:
            issues.append(f"Unknown Component.{enum_name} referenced in SettingsCatalog")
        elif serial not in recipe_components:
            missing_in_recipe.append(serial)
            issues.append(
                f"Component.{enum_name} ('{serial}') is required by SettingsCatalog but absent from recipe.json"
            )

    if not catalog["fex_default_elision_intact"]:
        issues.append("CatalogRuntime.kt fexToggle default-elision guard ('if (it != default) env(...)') missing")

    setting_id_set = set(catalog["setting_ids"])
    invalid_fix_keys: list[str] = []
    for idx, fix in enumerate(recipe.get("fixes", [])):
        for key in fix.get("values", {}):
            if key not in setting_id_set:
                invalid_fix_keys.append(f"fixes[{idx}].values['{key}']")
                issues.append(f"recipe.json fixes[{idx}] references unknown setting id '{key}'")

    # Scan Kotlin SDK sources for banned anti-patterns (ignoring comments)
    banned_hits: list[dict[str, Any]] = []
    sdk_src = REPO_ROOT / "sdk/src/main/kotlin"
    for kt in sorted(sdk_src.rglob("*.kt")):
        for lineno, line in enumerate(kt.read_text(encoding="utf-8").splitlines(), 1):
            stripped = line.strip()
            if stripped.startswith("//") or stripped.startswith("*"):
                continue
            for label, pat in BANNED_PATTERNS:
                if pat.search(line):
                    banned_hits.append(
                        {"pattern": label, "file": str(kt.relative_to(REPO_ROOT)), "line": lineno}
                    )
                    issues.append(f"Banned pattern '{label}' in {kt.relative_to(REPO_ROOT)}:{lineno}")

    # Bilingual XML parity across :sdk, :app, :ui
    i18n_summary: dict[str, Any] = {}
    for module in ("sdk", "app", "ui"):
        en_path = REPO_ROOT / module / "src/main/res/values/strings.xml"
        zh_path = REPO_ROOT / module / "src/main/res/values-zh-rCN/strings.xml"
        if not en_path.is_file():
            continue
        en_map = _parse_strings_xml(en_path, only_translatable=True)
        en_all = _parse_strings_xml(en_path, only_translatable=False)
        zh_map = _parse_strings_xml(zh_path) if zh_path.is_file() else {}
        missing_zh = sorted(set(en_map) - set(zh_map))
        extra_zh = sorted(set(zh_map) - set(en_all))
        placeholder_mismatches = []
        for k in sorted(set(en_map) & set(zh_map)):
            en_specs = _extract_format_specs(en_map[k])
            zh_specs = _extract_format_specs(zh_map[k])
            if en_specs != zh_specs:
                placeholder_mismatches.append({"key": k, "en": en_specs, "zh": zh_specs})
        i18n_summary[module] = {
            "en_keys": len(en_map),
            "zh_keys": len(zh_map),
            "missing_in_zh": missing_zh,
            "extra_in_zh": extra_zh,
            "placeholder_mismatches": placeholder_mismatches,
        }
        if missing_zh:
            issues.append(f":{module} strings.xml missing {len(missing_zh)} keys in values-zh-rCN")
        if extra_zh:
            issues.append(f":{module} strings.xml has {len(extra_zh)} orphan keys in values-zh-rCN")
        if placeholder_mismatches:
            issues.append(f":{module} has {len(placeholder_mismatches)} printf placeholder mismatches")

    return {
        "status": "PASS" if not issues else "FAIL",
        "recipe_id": recipe.get("id"),
        "runtime_name": recipe.get("runtime", {}).get("name"),
        "recipe_components": sorted(recipe_components),
        "catalog_setting_count": len(catalog["setting_ids"]),
        "catalog_required_components": catalog["required_components"],
        "fex_default_elision_intact": catalog["fex_default_elision_intact"],
        "fixes_count": len(recipe.get("fixes", [])),
        "invalid_fix_keys": invalid_fix_keys,
        "banned_pattern_hits": banned_hits,
        "i18n_parity": i18n_summary,
        "issues": issues,
    }


def _rva_to_offset(rva: int, sections: list[tuple[int, int, int, int]]) -> int | None:
    for vaddr, vsize, raw_ptr, raw_size in sections:
        span = max(vsize, raw_size)
        if vaddr <= rva < vaddr + span:
            off = raw_ptr + (rva - vaddr)
            return off
    return None


def _read_cstr(data: bytes, offset: int, limit: int = 256) -> str:
    if offset < 0 or offset >= len(data):
        return ""
    end = data.find(b"\x00", offset, min(len(data), offset + limit))
    if end == -1:
        end = min(len(data), offset + limit)
    return data[offset:end].decode("ascii", errors="replace")


def tool_inspect_pe_binary(args: dict[str, Any]) -> dict[str, Any]:
    raw_path = args.get("path", "")
    if not raw_path:
        raise ValueError("Missing required argument: path")
    path = _resolve_path(raw_path)
    if not path.is_file():
        raise FileNotFoundError(f"File not found: {path}")

    data = path.read_bytes()
    sha256 = hashlib.sha256(data).hexdigest()
    if len(data) < 0x40 or data[:2] != b"MZ":
        raise ValueError(f"Not a valid MZ/PE binary: {path}")

    pe_off = struct.unpack_from("<I", data, 0x3C)[0]
    if pe_off + 24 > len(data) or data[pe_off : pe_off + 4] != b"PE\x00\x00":
        raise ValueError(f"Missing PE signature at offset {pe_off:#x}: {path}")

    machine, num_sections, timestamp, _, _, opt_size, characteristics = struct.unpack_from(
        "<HHIIIHH", data, pe_off + 4
    )
    opt_off = pe_off + 24
    magic = struct.unpack_from("<H", data, opt_off)[0] if opt_size >= 2 else 0
    is_pe32_plus = magic == 0x20B

    subsystem = 0
    import_rva = 0
    import_size = 0
    if is_pe32_plus and opt_size >= 120:
        subsystem = struct.unpack_from("<H", data, opt_off + 68)[0]
        num_rva = struct.unpack_from("<I", data, opt_off + 108)[0]
        if num_rva >= 2 and opt_off + 128 <= len(data):
            import_rva, import_size = struct.unpack_from("<II", data, opt_off + 120)
    elif magic == 0x10B and opt_size >= 104:
        subsystem = struct.unpack_from("<H", data, opt_off + 68)[0]
        num_rva = struct.unpack_from("<I", data, opt_off + 92)[0]
        if num_rva >= 2 and opt_off + 112 <= len(data):
            import_rva, import_size = struct.unpack_from("<II", data, opt_off + 104)

    sec_off = opt_off + opt_size
    sections: list[tuple[int, int, int, int]] = []
    for i in range(num_sections):
        cur = sec_off + i * 40
        if cur + 40 > len(data):
            break
        vsize, vaddr, raw_size, raw_ptr = struct.unpack_from("<IIII", data, cur + 8)
        sections.append((vaddr, vsize, raw_ptr, raw_size))

    imports: list[str] = []
    if import_rva and import_size:
        idt_off = _rva_to_offset(import_rva, sections)
        if idt_off is not None:
            idx = 0
            while idt_off + (idx + 1) * 20 <= len(data) and idx < 256:
                ilt, ts, fwd, name_rva, iat = struct.unpack_from("<IIIII", data, idt_off + idx * 20)
                if ilt == 0 and ts == 0 and fwd == 0 and name_rva == 0 and iat == 0:
                    break
                name_off = _rva_to_offset(name_rva, sections)
                if name_off is not None:
                    dll = _read_cstr(data, name_off)
                    if dll:
                        imports.append(dll)
                idx += 1

    lower_imports = {d.lower() for d in imports}
    hints: list[str] = []
    if any(d.startswith("d3d12") for d in lower_imports):
        hints.append("D3D12 detected -> routes through vkd3d-proton + Mesa Turnip")
    if any(d in ("d3d11.dll", "d3d10core.dll", "d3d9.dll", "d3d8.dll", "dxgi.dll") for d in lower_imports):
        hints.append("Direct3D 8-11/DXGI detected -> routes through DXVK 3.1.1 + Mesa Turnip")
    if "ddraw.dll" in lower_imports:
        hints.append("DirectDraw detected -> routes through WineD3D -> Mesa Zink")
    if "opengl32.dll" in lower_imports:
        hints.append("OpenGL detected -> routes through Mesa WGL/Zink over Turnip")
    if "vulkan-1.dll" in lower_imports:
        hints.append("Native Vulkan detected -> direct wineandroid.drv -> Turnip KGSL HAL")
    if any(d.startswith("xinput") or d == "dinput8.dll" for d in lower_imports):
        hints.append("Gamepad API detected -> handled by native winebus/bus_android.c memfd backend")
    if any(d.startswith(("vcruntime140", "msvcp140", "concrt140")) for d in lower_imports):
        hints.append("MSVC 2015-2022 runtime imported -> verify game ships DLLs or needs vcrun2022")
    if "mscoree.dll" in lower_imports:
        hints.append(".NET Framework CLR imported (mscoree.dll) -> requires Wine-Mono (x86/x86_64)")
    if any(d.startswith("steam_api") for d in lower_imports):
        hints.append("Steam API DLL imported -> check steam_appid.txt / wine.steamAppId for Proton fixes")
    if not hints:
        hints.append("Standard Win32/CRT binary -> runs directly on Proton 11 Bionic + FEX")

    return {
        "file": path.name,
        "size_bytes": len(data),
        "sha256": sha256,
        "pe_format": "PE32+" if is_pe32_plus else "PE32",
        "architecture": PE_MACHINES.get(machine, f"unknown ({machine:#06x})"),
        "is_dll": bool(characteristics & 0x2000),
        "subsystem": PE_SUBSYSTEMS.get(subsystem, f"other ({subsystem})"),
        "section_count": num_sections,
        "imported_dlls": sorted(set(imports), key=str.lower),
        "amphora_hints": hints,
        "recipe_fix_match_snippet": {"exeName": path.name, "exeSha256": sha256},
    }


def tool_analyze_telemetry_capture(args: dict[str, Any]) -> dict[str, Any]:
    raw_path = args.get("path", "")
    if not raw_path:
        raise ValueError("Missing required argument: path")
    path = _resolve_path(raw_path)
    if not path.is_file():
        raise FileNotFoundError(f"Telemetry capture not found: {path}")

    text = path.read_text(encoding="utf-8", errors="replace")
    lines = text.splitlines()

    header = lines[0] if lines else ""
    layer_match = re.search(r"WINE_VULKAN_LAYER=(\S+)", text)
    layer_name = layer_match.group(1) if layer_match else None

    # Parse HWC composition for wine-vulkan layer
    hwc_comp = None
    hwc_transform = None
    hwc_source_crop = None
    if layer_name:
        for i, line in enumerate(lines):
            if layer_name in line and i + 1 < len(lines) and "|" in lines[i + 1]:
                parts = [p.strip() for p in lines[i + 1].split("|")]
                if len(parts) >= 7:
                    hwc_comp = parts[3]
                    hwc_transform = parts[4]
                    hwc_source_crop = parts[6]
                break

    ubwc_active = "RGBA_8888_UBWC" in text and "compressed: true" in text
    inline_rotator = bool(re.search(r"SDE\s*\|\s*Rot-inl", text))
    force_client_false = "forceClientComposition=false" in text

    # Parse SurfaceFlinger --latency timestamps
    latency_idx = next((i for i, l in enumerate(lines) if "--- SURFACEFLINGER LATENCY ---" in l), None)
    fps_stats: dict[str, Any] = {}
    if latency_idx is not None:
        refresh_ns: int | None = None
        present_ts: list[int] = []
        for l in lines[latency_idx + 1 :]:
            if l.startswith("--- "):
                break
            s = l.strip()
            if not s or s.startswith("LATENCY_LAYER:"):
                continue
            if s.isdigit() and refresh_ns is None:
                refresh_ns = int(s)
                continue
            cols = s.split()
            if len(cols) == 3 and all(c.isdigit() for c in cols):
                ts = int(cols[1])
                if 0 < ts < 9223372036854775807:
                    present_ts.append(ts)
        deltas_ms = [
            (b - a) / 1e6
            for a, b in zip(present_ts, present_ts[1:])
            if 0 < (b - a) < 2_000_000_000
        ]
        if deltas_ms:
            sorted_ms = sorted(deltas_ms)
            avg_ms = statistics.mean(deltas_ms)
            p95_ms = sorted_ms[min(len(sorted_ms) - 1, int(len(sorted_ms) * 0.95))]
            p99_ms = sorted_ms[min(len(sorted_ms) - 1, int(len(sorted_ms) * 0.99))]
            worst_1pct_count = max(1, len(sorted_ms) // 100)
            low_1pct_ms = statistics.mean(sorted_ms[-worst_1pct_count:])
            fps_stats = {
                "frame_samples": len(deltas_ms),
                "display_refresh_hz": round(1e9 / refresh_ns, 2) if refresh_ns else None,
                "avg_fps": round(1000.0 / avg_ms, 2),
                "avg_frame_ms": round(avg_ms, 2),
                "p95_frame_ms": round(p95_ms, 2),
                "p99_frame_ms": round(p99_ms, 2),
                "low_1pct_fps": round(1000.0 / low_1pct_ms, 2),
            }

    # Parse Adreno KGSL GPU metrics
    gpu: dict[str, Any] = {}
    if m := re.search(r"kgsl/gpuclk=(\d+)", text):
        gpu["clock_mhz"] = round(int(m.group(1)) / 1e6, 1)
    if m := re.search(r"kgsl/max_gpuclk=(\d+)", text):
        gpu["max_clock_mhz"] = round(int(m.group(1)) / 1e6, 1)
    if m := re.search(r"kgsl/gpu_busy_percentage=(\d+)", text):
        gpu["busy_pct"] = int(m.group(1))
    if m := re.search(r"kgsl/temp=(\d+)", text):
        gpu["temp_c"] = round(int(m.group(1)) / 1000.0, 1)

    # Parse Thermal zones & Battery
    cpu_temps = [int(m.group(1)) / 1000.0 for m in re.finditer(r"^\s*cpu-[\w-]+=(\d+)", text, re.M)]
    batt_temp_m = re.search(r"^\s*battery=(\d+)", text, re.M)
    skin_temp_m = re.search(r"^\s*quiet-therm=(\d+)", text, re.M)
    thermals = {
        "max_cpu_c": round(max(cpu_temps), 1) if cpu_temps else None,
        "battery_c": round(int(batt_temp_m.group(1)) / 1000.0, 1) if batt_temp_m else None,
        "skin_c": round(int(skin_temp_m.group(1)) / 1000.0, 1) if skin_temp_m else None,
    }

    # Parse AudioFlinger active tracks & underruns
    active_audio_tracks = []
    af_idx = next((i for i, l in enumerate(lines) if "--- AUDIOFLINGER ---" in l), None)
    if af_idx is not None:
        for l in lines[af_idx + 1 :]:
            m = re.match(
                r"^\s*(\d+)\s+yes\s+(\d+)/\s*\d+\s+\d+\s+\d+\s+\w\s+0x[0-9a-fA-F]+\s+[0-9a-fA-F]+\s+[0-9a-fA-F]+\s+(\d+)\s+.*?\s+[Af]\s+(\d+)\s+(\d+)\s+(?:true|false)\s+(?:true|false)\s+([\d.]+)",
                l,
            )
            if m:
                active_audio_tracks.append(
                    {
                        "track_id": int(m.group(1)),
                        "pid": int(m.group(2)),
                        "sample_rate_hz": int(m.group(3)),
                        "underruns": int(m.group(4)),
                        "flushed": int(m.group(5)),
                        "latency_ms": float(m.group(6)),
                    }
                )
    # Deduplicate repeated track rows (Active + Fast tracks section)
    seen_tracks: dict[int, dict[str, Any]] = {}
    for t in active_audio_tracks:
        seen_tracks.setdefault(t["track_id"], t)
    tracks = list(seen_tracks.values())

    # Parse top process memory from smaps_rollup
    proc_rss: list[dict[str, Any]] = []
    cur_name: str | None = None
    cur_rss: int | None = None
    cur_pss: int | None = None
    for l in lines:
        if l.startswith("Name:\t"):
            if cur_name and cur_rss is not None:
                proc_rss.append({"name": cur_name, "rss_mb": round(cur_rss / 1024.0, 1), "pss_mb": round((cur_pss or 0) / 1024.0, 1)})
            cur_name = l.split("\t", 1)[1].strip()
            cur_rss = None
            cur_pss = None
        elif l.startswith("VmRSS:"):
            m = re.search(r"(\d+)\s*kB", l)
            if m:
                cur_rss = int(m.group(1))
        elif l.startswith("Pss:"):
            m = re.search(r"(\d+)\s*kB", l)
            if m:
                cur_pss = int(m.group(1))
    if cur_name and cur_rss is not None:
        proc_rss.append({"name": cur_name, "rss_mb": round(cur_rss / 1024.0, 1), "pss_mb": round((cur_pss or 0) / 1024.0, 1)})
    proc_rss.sort(key=lambda x: x["rss_mb"], reverse=True)

    anomalies: list[str] = []
    if hwc_comp and hwc_comp != "DEVICE":
        anomalies.append(f"HWC fell back from DEVICE to {hwc_comp} composition")
    if not ubwc_active:
        anomalies.append("RGBA_8888_UBWC compressed AHardwareBuffer not confirmed in capture")
    if any(t["underruns"] > 0 for t in tracks):
        anomalies.append("Non-zero AudioFlinger underruns detected")
    if thermals["max_cpu_c"] is not None and thermals["max_cpu_c"] >= 95.0:
        anomalies.append(f"CPU junction temperature {thermals['max_cpu_c']}°C is near thermal throttling limit")

    return {
        "capture_header": header,
        "wine_vulkan_layer": layer_name,
        "hwc": {
            "composition_type": hwc_comp,
            "transform": hwc_transform,
            "source_crop": hwc_source_crop,
            "ubwc_compressed": ubwc_active,
            "inline_sde_rotator": inline_rotator,
            "force_client_composition_false": force_client_false,
        },
        "frame_pacing": fps_stats,
        "gpu_kgsl": gpu,
        "thermals": thermals,
        "top_processes_memory": proc_rss[:5],
        "audio_active_tracks": tracks,
        "verdict": "HEALTHY" if not anomalies else "ATTENTION",
        "anomalies": anomalies,
    }


def tool_inspect_tracking_evidence(_args: dict[str, Any]) -> dict[str, Any]:
    recipe_path = REPO_ROOT / "sdk/src/main/assets/amphora/recipe.json"
    recipe = json.loads(recipe_path.read_text(encoding="utf-8"))
    pinned_id = recipe["id"]

    files_to_check = [
        "README.md",
        "README_ZH.md",
        "docs/TRACKING.md",
        ".kiro/steering/architecture-decisions.md",
        ".kiro/steering/device-testing-workflow.md",
    ]
    recipe_pat = re.compile(r"2026\.\d{2}-m\d+(?:\.\d+)?")
    file_versions: dict[str, list[str]] = {}
    drifted_files: list[str] = []

    for rel in files_to_check:
        p = REPO_ROOT / rel
        if not p.is_file():
            continue
        found = sorted(set(recipe_pat.findall(p.read_text(encoding="utf-8"))))
        file_versions[rel] = found
        if pinned_id not in found:
            drifted_files.append(rel)

    tracking_text = (REPO_ROOT / "docs/TRACKING.md").read_text(encoding="utf-8")
    headings = [l.lstrip("# ").strip() for l in tracking_text.splitlines() if l.startswith("## ")]

    return {
        "pinned_recipe_id": pinned_id,
        "runtime": {
            "name": recipe["runtime"]["name"],
            "download_mib": round(recipe["runtime"]["size"] / (1024 * 1024), 1),
            "unpacked_mib": round(recipe["runtime"]["bytes"] / (1024 * 1024), 1),
            "files": recipe["runtime"]["files"],
            "sha256_prefix": recipe["runtime"]["sha256"][:16],
        },
        "components": recipe["components"],
        "tracking_sections": headings[-6:],
        "recipe_mentions_by_file": file_versions,
        "version_drift_files": drifted_files,
    }


def tool_check_android_device(args: dict[str, Any]) -> dict[str, Any]:
    adb = shutil.which("adb")
    if not adb:
        return {"connected": False, "reason": "adb not found on PATH (offline host mode)"}

    serial = args.get("serial") or os.environ.get("ANDROID_SERIAL")
    try:
        devs = subprocess.run([adb, "devices"], capture_output=True, text=True, timeout=5, check=False)
    except Exception as exc:
        return {"connected": False, "reason": f"adb invocation failed: {exc}"}

    online = [
        line.split("\t")[0]
        for line in devs.stdout.splitlines()[1:]
        if "\tdevice" in line
    ]
    if not online:
        return {"connected": False, "reason": "no Android device attached"}
    target = serial if serial in online else online[0]

    def _adb_shell(cmd: str) -> str:
        r = subprocess.run([adb, "-s", target, "shell", cmd], capture_output=True, text=True, timeout=8, check=False)
        return r.stdout.strip()

    model = _adb_shell("getprop ro.product.model")
    android_ver = _adb_shell("getprop ro.build.version.release")
    abi = _adb_shell("getprop ro.product.cpu.abi")
    pkg_ver = _adb_shell("dumpsys package app.amphora | grep -E 'versionName|versionCode' | head -n 2")
    stray = _adb_shell("ps -A -o PID,NAME,ARGS | grep -E 'wineserver|explorer\\.exe|services\\.exe|winedevice\\.exe' | grep -v grep")
    stray_lines = [l for l in stray.splitlines() if l.strip()]

    return {
        "connected": True,
        "serial": target,
        "model": model,
        "android_version": android_ver,
        "abi": abi,
        "app_amphora": pkg_ver,
        "stray_wine_processes": len(stray_lines),
        "stray_details": stray_lines[:10],
    }


TOOLS: list[dict[str, Any]] = [
    {
        "name": "audit_recipe_catalog",
        "description": (
            "Audit Amphora's recipe.json, SettingsCatalog/Catalog*.kt component gates, "
            "fexToggle default-elision invariant, banned anti-patterns (DXVK_ASYNC, Box64, etc.), "
            "and English/Chinese strings.xml key & printf placeholder parity across :sdk, :app, :ui."
        ),
        "inputSchema": {"type": "object", "properties": {}, "additionalProperties": False},
    },
    {
        "name": "inspect_pe_binary",
        "description": (
            "Parse a Windows PE (.exe/.dll) binary's COFF/Optional headers, SHA-256, architecture "
            "(x86_64 vs 32-bit WoW64 vs ARM64), and Import Directory Table DLLs, returning Amphora "
            "graphics/runtime routing hints and a ready-to-paste recipe.json FixMatch snippet."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "path": {
                    "type": "string",
                    "description": "Path to a Windows .exe or .dll (relative to repo root or absolute).",
                }
            },
            "required": ["path"],
            "additionalProperties": False,
        },
    },
    {
        "name": "analyze_telemetry_capture",
        "description": (
            "Analyze an Amphora Android hardware telemetry capture file: computes Avg/1% Low FPS & "
            "P99 frame time from SurfaceFlinger --latency, verifies HWC DEVICE direct scanout and "
            "RGBA_8888_UBWC + SDE inline rotation, Adreno KGSL GPU clocks/utilization/temp, "
            "SoC thermals, process RSS/PSS, and AudioFlinger underruns."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "path": {
                    "type": "string",
                    "description": "Path to a telemetry capture text file (relative to repo root or absolute).",
                }
            },
            "required": ["path"],
            "additionalProperties": False,
        },
    },
    {
        "name": "inspect_tracking_evidence",
        "description": (
            "Summarize the pinned runtime in recipe.json and check version/documentation alignment "
            "across README.md, README_ZH.md, docs/TRACKING.md, and .kiro/steering/."
        ),
        "inputSchema": {"type": "object", "properties": {}, "additionalProperties": False},
    },
    {
        "name": "check_android_device",
        "description": (
            "Optional read-only adb check: reports connected Android device model, installed "
            "app.amphora version, and verifies zero stray Wine child processes. Safely returns "
            "connected=false when run on a machine without an Android device."
        ),
        "inputSchema": {
            "type": "object",
            "properties": {
                "serial": {
                    "type": "string",
                    "description": "Optional Android device serial (defaults to ANDROID_SERIAL or first online device).",
                }
            },
            "additionalProperties": False,
        },
    },
]

TOOL_DISPATCH = {
    "audit_recipe_catalog": tool_audit_recipe_catalog,
    "inspect_pe_binary": tool_inspect_pe_binary,
    "analyze_telemetry_capture": tool_analyze_telemetry_capture,
    "inspect_tracking_evidence": tool_inspect_tracking_evidence,
    "check_android_device": tool_check_android_device,
}


def handle_request(req: dict[str, Any]) -> dict[str, Any] | None:
    req_id = req.get("id")
    method = req.get("method", "")
    params = req.get("params") or {}

    if method == "notifications/initialized" or (method.startswith("notifications/") and req_id is None):
        return None

    if method == "initialize":
        client_ver = params.get("protocolVersion", SUPPORTED_PROTOCOLS[0])
        proto = client_ver if client_ver in SUPPORTED_PROTOCOLS else SUPPORTED_PROTOCOLS[0]
        return {
            "jsonrpc": "2.0",
            "id": req_id,
            "result": {
                "protocolVersion": proto,
                "capabilities": {"tools": {}},
                "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION},
            },
        }

    if method == "ping":
        return {"jsonrpc": "2.0", "id": req_id, "result": {}}

    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": req_id, "result": {"tools": TOOLS}}

    if method == "tools/call":
        name = params.get("name")
        arguments = params.get("arguments") or {}
        fn = TOOL_DISPATCH.get(name)
        if fn is None:
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "error": {"code": -32602, "message": f"Unknown tool: {name}"},
            }
        try:
            payload = fn(arguments)
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "content": [{"type": "text", "text": json.dumps(payload, indent=2, ensure_ascii=False)}],
                    "isError": False,
                },
            }
        except Exception as exc:
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "content": [{"type": "text", "text": f"Error in {name}: {exc}"}],
                    "isError": True,
                },
            }

    return {
        "jsonrpc": "2.0",
        "id": req_id,
        "error": {"code": -32601, "message": f"Method not found: {method}"},
    }


def _read_message(stream: Any) -> tuple[dict[str, Any] | None, bool]:
    """Read one JSON-RPC message; returns (message_or_none, used_content_length_framing)."""
    while True:
        line = stream.readline()
        if not line:
            return None, False
        stripped = line.strip()
        if not stripped:
            continue
        if stripped.lower().startswith(b"content-length:"):
            length = int(stripped.split(b":", 1)[1].strip())
            while True:
                hdr = stream.readline()
                if not hdr or hdr in (b"\r\n", b"\n"):
                    break
            body = stream.read(length)
            return json.loads(body.decode("utf-8")), True
        return json.loads(stripped.decode("utf-8")), False


def _write_message(stream: Any, msg: dict[str, Any], framed: bool) -> None:
    encoded = json.dumps(msg, ensure_ascii=False).encode("utf-8")
    if framed:
        stream.write(f"Content-Length: {len(encoded)}\r\n\r\n".encode("ascii") + encoded)
    else:
        stream.write(encoded + b"\n")
    stream.flush()


def main() -> int:
    stdin = sys.stdin.buffer
    stdout = sys.stdout.buffer
    while True:
        try:
            req, framed = _read_message(stdin)
        except Exception as exc:
            _write_message(
                stdout,
                {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": f"Parse error: {exc}"}},
                False,
            )
            continue
        if req is None:
            return 0
        resp = handle_request(req)
        if resp is not None:
            _write_message(stdout, resp, framed)


if __name__ == "__main__":
    raise SystemExit(main())
