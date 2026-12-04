# Amphora Inspector MCP Server

Pure Python 3 standard-library stdio [Model Context Protocol](https://modelcontextprotocol.io/) server (`tools/mcp/amphora_mcp.py`) wired into `.kiro/settings/mcp.json` and used by Amphora's Kiro custom agents (`.kiro/agents/`).

No third-party Python packages or Android device are required to run or verify the server.

## Exposed Tools

| Tool | Purpose |
|---|---|
| `audit_recipe_catalog` | Audits `recipe.json` vs `SettingsCatalog`/`Catalog*.kt` `Component` gates, `fexToggle` default-elision, banned anti-patterns (`DXVK_ASYNC`, `wowbox64`, etc.), and EN/ZH `strings.xml` key & placeholder parity across `:sdk`, `:app`, `:ui`. |
| `inspect_pe_binary` | Parses Windows PE/COFF headers, SHA-256, architecture (`x86_64` vs 32-bit WoW64 vs ARM64), and Import Directory Table DLLs, emitting Amphora routing hints and a `recipe.json` `FixMatch` snippet. |
| `analyze_telemetry_capture` | Parses Android hardware telemetry captures (`SurfaceFlinger` HWC `DEVICE`/UBWC/`--latency` FPS & P99, Adreno `kgsl-3d0` GPU clock/busy/temp, SoC thermals, `smaps_rollup` PSS, and `AudioFlinger` underruns). |
| `inspect_tracking_evidence` | Summarizes the pinned `recipe.json` runtime artifact and flags recipe version drift across `README.md`, `README_ZH.md`, `docs/TRACKING.md`, and `.kiro/steering/`. |
| `check_android_device` | Optional read-only `adb` check for connected device info and zero stray Wine processes (gracefully returns `connected: false` on offline hosts). |

## Quick Verification

```bash
python3 -m unittest discover -s tools/mcp -p 'test_*.py' -v
kiro-cli mcp list
kiro-cli agent list
```
