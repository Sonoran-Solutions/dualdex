#!/usr/bin/env python3
"""Batch Phase 0 ROM-evidence runner for a private local directory of .gba ROMs.

Host-only, Python standard library, read-only on ROM inputs. Scans `--roms-dir`
for `.gba` files, classifies each via `rom_identify.py --json`, runs the
matching family table extractor (`vanilla_inplace_extract.py`, `cfru_extract.py`
with optional auto-detected vanilla FireRed `--base`, or `expansion_extract.py`),
and optionally runs `rom_observe.py` when `--core` and `--movie` are provided.

Writes a sanitized summary manifest (`phase0-summary.json`) and per-ROM
sanitized JSON reports (`reports/<slug>.json`) to `--out-dir`, which MUST lie
outside any Git checkout unless `--allow-synthetic` is supplied for unit tests.
Never emits ROM, save, or RAM bytes and never records local filesystem paths.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from rom_identify import FIRERED_CODES, RETAIL_SIZE
from rom_observe import MAX_BOOTS, sanitize_error
from rowe_observe import require_private_directory
from ups_identity import MAX_ROM, require

HERE = Path(__file__).resolve().parent
RETAIL_FIRERED_REV0_SHA256 = "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac"
VANILLA_INPLACE_CODES = ("BPRE", "BPGE", "BPEE", "AXVE", "AXPE")


def _safe_slug(stem: str, sha256: str) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9_-]+", "-", stem).strip("-_").lower()
    if not cleaned:
        cleaned = "rom"
    return f"{cleaned[:40]}-{sha256[:12]}"


def _safe_label(path: Path) -> str:
    name = path.name
    if "/" in name or "\\" in name:
        return "rom.gba"
    return name


def _run_json_tool(cmd: list[str], *, timeout: int = 120) -> tuple[int, dict | None, str]:
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, check=False)
    stdout = proc.stdout.strip()
    payload = None
    if stdout:
        try:
            payload = json.loads(stdout)
        except json.JSONDecodeError:
            payload = None
    err = proc.stderr.strip()
    if err and ("/" in err or "\\" in err):
        err = f"tool exited {proc.returncode}"
    return proc.returncode, payload, err


def _discover_gba_files(roms_dir: Path) -> list[Path]:
    require(roms_dir.exists() and roms_dir.is_dir(), "roms-dir must be an existing directory")
    files = [
        p for p in roms_dir.rglob("*")
        if p.is_file() and p.suffix.lower() == ".gba"
    ]
    files.sort(key=lambda p: p.relative_to(roms_dir).as_posix())
    return files


def _select_extractor(identify_report: dict) -> tuple[str | None, str | None]:
    family = identify_report.get("family")
    code = identify_report.get("header", {}).get("game_code")
    if family == "pokeemerald-expansion":
        return "expansion_extract.py", None
    if family == "cfru-inplace":
        return "cfru_extract.py", None
    if family in ("firered-inplace", "emerald-inplace"):
        return "vanilla_inplace_extract.py", None
    if family == "vanilla-retail":
        if code in VANILLA_INPLACE_CODES:
            return "vanilla_inplace_extract.py", None
        return None, "SKIPPED_UNSUPPORTED_GAME_CODE"
    return None, "SKIPPED_UNKNOWN_FAMILY"


def _auto_detect_firered_base(identified: list[tuple[Path, dict]]) -> tuple[Path | None, str | None]:
    candidates: list[tuple[int, Path, str]] = []
    for path, report in identified:
        header = report.get("header", {})
        rom_meta = report.get("rom", {})
        sha = rom_meta.get("sha256")
        if (
            report.get("family") == "vanilla-retail"
            and header.get("game_code") == "BPRE"
            and header.get("revision") == 0
            and rom_meta.get("bytes") == RETAIL_SIZE
            and isinstance(sha, str)
        ):
            priority = 0 if sha == RETAIL_FIRERED_REV0_SHA256 else 1
            candidates.append((priority, path, sha))
    if not candidates:
        return None, None
    candidates.sort(key=lambda item: (item[0], item[1].name))
    _, best_path, best_sha = candidates[0]
    return best_path, best_sha


def _summarize_tables(tables: dict | None) -> dict:
    if not isinstance(tables, dict):
        return {}
    summary = {}
    for name, entry in tables.items():
        if not isinstance(entry, dict):
            continue
        item = {
            "sanity_ok": bool(entry.get("sanity_ok")),
            "gba_address": entry.get("gba_address"),
            "stride": entry.get("stride"),
            "count_estimate": entry.get("count_estimate"),
            "table_sha256": entry.get("table_sha256"),
        }
        if not item["sanity_ok"] and "reason" in entry:
            item["reason"] = entry["reason"]
        summary[name] = item
    return summary


def _write_json(path: Path, data: dict, *, overwrite: bool) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    mode = "w" if overwrite else "x"
    with path.open(mode, encoding="utf-8") as handle:
        handle.write(json.dumps(data, indent=2, sort_keys=True) + "\n")


def _paths_overlap(a: Path, b: Path) -> bool:
    ra, rb = a.resolve(), b.resolve()
    if ra == rb:
        return True
    if a.exists() and b.exists():
        try:
            if os.path.samefile(a, b):
                return True
        except OSError:
            pass
    return False


def run_batch(args: argparse.Namespace) -> tuple[int, dict]:
    roms_dir: Path = args.roms_dir
    out_dir: Path = args.out_dir

    if not args.allow_synthetic:
        require_private_directory(out_dir)

    require((args.core is None) == (args.movie is None),
            "--core and --movie must be supplied together")
    require(not _paths_overlap(roms_dir, out_dir),
            "out-dir must be distinct from roms-dir")
    if out_dir.exists():
        require(out_dir.is_dir(), "out-dir must be a directory")
        summary_path = out_dir / "phase0-summary.json"
        if summary_path.exists() and not args.overwrite:
            raise ValueError("phase0-summary.json already exists in out-dir (pass --overwrite to replace)")

    gba_files = _discover_gba_files(roms_dir)

    # Validate explicit inputs before touching any ROM.
    explicit_base_sha = None
    if args.base is not None:
        require(args.base.is_file(), "base ROM must be an existing file")
        require(args.base.stat().st_size <= MAX_ROM, "base ROM exceeds size limit")
        rc, base_ident, err = _run_json_tool([sys.executable, str(HERE / "rom_identify.py"), str(args.base), "--json"])
        if rc != 0 or not isinstance(base_ident, dict):
            raise ValueError(f"failed to inspect base ROM: {err or 'identify error'}")
        require(base_ident.get("header", {}).get("game_code") in FIRERED_CODES,
                "base ROM must have a FireRed/LeafGreen game code")
        explicit_base_sha = base_ident.get("rom", {}).get("sha256")

    observe_enabled = args.core is not None and args.movie is not None
    if observe_enabled:
        require(args.core.is_file(), "core library must be an existing file")
        require(args.movie.is_file(), "movie file must be an existing file")

    out_dir.mkdir(parents=True, exist_ok=True)
    summary_path = out_dir / "phase0-summary.json"

    if not gba_files:
        summary = {
            "schema_version": 1,
            "status": "NO_ROMS_FOUND",
            "verdict": "NOT_A_SUPPORT_VERDICT",
            "rom_count": 0,
            "extracted_ok_count": 0,
            "error_count": 0,
            "base_firered_sha256": explicit_base_sha,
            "observe_enabled": observe_enabled,
            "roms": [],
        }
        _write_json(summary_path, summary, overwrite=args.overwrite)
        return 0, summary

    # Pass 1: Identify every .gba file cleanly.
    identified_entries: list[tuple[Path, dict | None, str | None]] = []
    valid_identified: list[tuple[Path, dict]] = []
    for rom_path in gba_files:
        if any(_paths_overlap(rom_path, p) for p in (summary_path,)):
            raise ValueError("output collides with an input ROM")
        rc, ident, err = _run_json_tool([sys.executable, str(HERE / "rom_identify.py"), str(rom_path), "--json"])
        if rc != 0 or not isinstance(ident, dict):
            identified_entries.append((rom_path, None, err or f"rom_identify exited {rc}"))
        else:
            identified_entries.append((rom_path, ident, None))
            valid_identified.append((rom_path, ident))

    base_path = args.base
    base_sha = explicit_base_sha
    if base_path is None:
        base_path, base_sha = _auto_detect_firered_base(valid_identified)

    # Pass 2: Extract tables (+ optional observe) per ROM and write sanitized reports.
    used_slugs: set[str] = set()
    summary_roms: list[dict] = []
    extracted_ok_count = 0
    error_count = 0

    for idx, (rom_path, ident, ident_err) in enumerate(identified_entries):
        label = _safe_label(rom_path)
        if ident is None:
            error_count += 1
            slug = f"error-{idx}"
            report_rel = f"reports/{slug}.json"
            per_rom = {
                "schema_version": 1,
                "verdict": "NOT_A_SUPPORT_VERDICT",
                "label": label,
                "status": "IDENTIFY_ERROR",
                "error": ident_err or "rom_identify failed",
                "identify": None,
                "extractor": None,
                "extraction": None,
                "observation": None,
            }
            _write_json(out_dir / report_rel, per_rom, overwrite=args.overwrite)
            summary_roms.append({
                "label": label,
                "rom_sha256": None,
                "rom_crc32": None,
                "rom_size": None,
                "game_code": None,
                "title": None,
                "family": "unknown",
                "base_config_id": None,
                "extractor": None,
                "extraction_status": "IDENTIFY_ERROR",
                "has_runtime_config": False,
                "tables_summary": {},
                "observation_status": None,
                "report_file": report_rel,
            })
            continue

        rom_meta = ident.get("rom", {})
        header = ident.get("header", {})
        rom_sha = rom_meta.get("sha256", "0" * 64)
        slug = _safe_slug(rom_path.stem, rom_sha)
        if slug in used_slugs:
            slug = f"{slug}-{idx}"
        used_slugs.add(slug)
        report_rel = f"reports/{slug}.json"

        extractor_script, skip_status = _select_extractor(ident)
        extraction_payload = None
        extraction_status = skip_status or "SKIPPED"

        if extractor_script is not None:
            cmd = [sys.executable, str(HERE / extractor_script), "--rom", str(rom_path)]
            if extractor_script == "cfru_extract.py" and base_path is not None and not _paths_overlap(rom_path, base_path):
                cmd.extend(["--base", str(base_path)])
            rc, ext_json, ext_err = _run_json_tool(cmd)
            if rc != 0 or not isinstance(ext_json, dict):
                error_count += 1
                extraction_status = "EXTRACTOR_ERROR"
                extraction_payload = {
                    "status": "EXTRACTOR_ERROR",
                    "error": ext_err or f"{extractor_script} exited {rc}",
                }
            else:
                extraction_payload = ext_json
                extraction_status = str(ext_json.get("status", "UNKNOWN"))
                if extraction_status == "OK":
                    extracted_ok_count += 1

        observation_payload = None
        observation_status = None
        observation_rel = None
        if observe_enabled:
            observation_rel = f"observations/{slug}.observe.json"
            obs_path = out_dir / observation_rel
            obs_path.parent.mkdir(parents=True, exist_ok=True)
            obs_cmd = [
                sys.executable, str(HERE / "rom_observe.py"),
                "--rom", str(rom_path),
                "--core", str(args.core),
                "--movie", str(args.movie),
                "--output", str(obs_path),
                "--boots", str(args.boots),
                "--boot-jitter", str(args.boot_jitter),
            ]
            if args.library is not None:
                obs_cmd.extend(["--library", str(args.library)])
            for probe in args.probe:
                obs_cmd.extend(["--probe", probe])
            obs_rc, _, obs_err = _run_json_tool(obs_cmd, timeout=300)
            if obs_path.is_file():
                try:
                    observation_payload = json.loads(obs_path.read_text(encoding="utf-8"))
                    observation_status = str(observation_payload.get("status", "FAIL"))
                except (OSError, json.JSONDecodeError):
                    observation_status = "FAIL"
                    observation_payload = {"status": "FAIL", "error": obs_err or f"rom_observe exited {obs_rc}"}
            else:
                observation_status = "FAIL"
                observation_payload = {"status": "FAIL", "error": obs_err or f"rom_observe exited {obs_rc}"}
            if observation_status != "OBSERVED":
                error_count += 1

        per_rom = {
            "schema_version": 1,
            "verdict": "NOT_A_SUPPORT_VERDICT",
            "label": label,
            "identify": ident,
            "extractor": extractor_script,
            "extraction": extraction_payload,
            "runtime_config": extraction_payload.get("runtime_config") if isinstance(extraction_payload, dict) else None,
            "observation_file": observation_rel,
            "observation": observation_payload,
        }
        _write_json(out_dir / report_rel, per_rom, overwrite=args.overwrite)

        tables = extraction_payload.get("tables") if isinstance(extraction_payload, dict) else None
        has_runtime_config = isinstance(per_rom["runtime_config"], dict)
        summary_roms.append({
            "label": label,
            "rom_sha256": rom_sha,
            "rom_crc32": rom_meta.get("crc32"),
            "rom_size": rom_meta.get("bytes"),
            "game_code": header.get("game_code"),
            "title": header.get("title"),
            "family": ident.get("family"),
            "base_config_id": ident.get("base_config_id"),
            "extractor": extractor_script,
            "extraction_status": extraction_status,
            "has_runtime_config": has_runtime_config,
            "tables_summary": _summarize_tables(tables),
            "observation_status": observation_status,
            "observation_file": observation_rel,
            "report_file": report_rel,
        })

    overall_status = "OK" if error_count == 0 else ("PARTIAL" if len(summary_roms) > error_count else "FAIL")
    summary = {
        "schema_version": 1,
        "status": overall_status,
        "verdict": "NOT_A_SUPPORT_VERDICT",
        "rom_count": len(summary_roms),
        "extracted_ok_count": extracted_ok_count,
        "error_count": error_count,
        "base_firered_sha256": base_sha,
        "observe_enabled": observe_enabled,
        "roms": summary_roms,
    }
    _write_json(summary_path, summary, overwrite=True)
    return (0 if error_count == 0 else 1), summary


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--roms-dir", type=Path, required=True, help="Private local directory of .gba ROMs")
    parser.add_argument("--out-dir", type=Path, required=True, help="Output directory outside any Git checkout")
    parser.add_argument("--base", type=Path, default=None, help="Optional vanilla FireRed rev 0 ROM for cfru_extract.py")
    parser.add_argument("--core", type=Path, default=None, help="Optional libretro core (.so) to run rom_observe.py")
    parser.add_argument("--movie", type=Path, default=None, help="Optional observation movie for rom_observe.py")
    parser.add_argument("--library", type=Path, default=None, help="Optional probe_host.so override for rom_observe.py")
    parser.add_argument("--boots", type=int, default=2, choices=range(2, MAX_BOOTS + 1), help="Boots for rom_observe.py")
    parser.add_argument("--boot-jitter", type=int, default=7, help="Extra idle frames per boot for rom_observe.py")
    parser.add_argument("--probe", action="append", default=[], metavar="NAME=0xADDR:SIZE", help="Optional probe passed to rom_observe.py")
    parser.add_argument("--overwrite", action="store_true", help="Overwrite existing reports in --out-dir")
    parser.add_argument("--allow-synthetic", action="store_true", help="Allow --out-dir inside a Git checkout for synthetic tests")
    args = parser.parse_args(argv)
    try:
        rc, _ = run_batch(args)
        return rc
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        if isinstance(error, ValueError) and str(error) == "private captures/cartridges must be outside Git checkouts":
            print(f"FAIL: {error}", file=sys.stderr)
        else:
            print(f"FAIL: {sanitize_error(error)}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
