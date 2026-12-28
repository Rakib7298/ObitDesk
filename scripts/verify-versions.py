#!/usr/bin/env python3
"""Verify that OrbitDesk uses a single consistent version across all build manifests."""

from __future__ import annotations

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent


def parse_version_properties(path: pathlib.Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        key, sep, val = line.partition("=")
        if not sep:
            raise ValueError(f"Malformed line in {path}: {raw_line!r}")
        values[key.strip()] = val.strip()
    return values


def main() -> int:
    props = parse_version_properties(ROOT / "version.properties")
    expected_version = props["VERSION_NAME"]
    expected_contract = props["UNIFFI_CONTRACT_VERSION"]

    errors: list[str] = []

    cargo_toml = (ROOT / "rust" / "Cargo.toml").read_text(encoding="utf-8")
    m = re.search(r'(?m)^version\s*=\s*"([^"]+)"', cargo_toml)
    if not m or m.group(1) != expected_version:
        errors.append(
            f"rust/Cargo.toml workspace version mismatch: expected {expected_version!r}, found {m.group(1) if m else None!r}"
        )

    domain_rs = (ROOT / "rust" / "crates" / "orbit-domain" / "src" / "lib.rs").read_text(
        encoding="utf-8"
    )
    mc = re.search(r"pub const UNIFFI_CONTRACT_VERSION:\s*u32\s*=\s*(\d+);", domain_rs)
    if not mc or mc.group(1) != expected_contract:
        errors.append(
            f"orbit-domain UNIFFI_CONTRACT_VERSION mismatch: expected {expected_contract!r}, found {mc.group(1) if mc else None!r}"
        )

    if errors:
        for err in errors:
            print(f"[ERROR] {err}", file=sys.stderr)
        return 1

    print(
        f"[OK] OrbitDesk version consistency verified: version={expected_version}, "
        f"versionCode={props['VERSION_CODE']}, uniffiContract={expected_contract}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
