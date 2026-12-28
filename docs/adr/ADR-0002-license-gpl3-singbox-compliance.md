# ADR-0002: Adoption of GPL-3.0-or-later for `sing-box` Compliance

- **Status:** Accepted (User Approved)
- **Date:** 2026-12-27

## Context

During the M0 dependency and license audit, we verified that:
- `ObitDesk` was initialized with `Apache-2.0`.
- Full-device Android VPN support (M9) requires embedding/linking a pinned version of `github.com/sagernet/sing-box`, which is licensed under **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)**.
- Distributing an Android APK that links or bundles `sing-box` in-process while claiming the combined work is solely `Apache-2.0` violates the copyleft requirements of GPL-3.0.
- According to the Free Software Foundation, `Apache-2.0` is one-way compatible with `GPL-3.0-or-later`.

## Decision

1. Update OrbitDesk's project and distribution license to **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)**.
2. Retain full third-party license notices for all permissive dependencies (Apache-2.0, MIT, BSD, MPL-2.0, SIL OFL-1.1) and pin exact versions of `sing-box` in M9 with complete source reproducibility instructions.
3. Keep OrbitDesk 100% original code, branding, icons, and layouts (no proprietary or copied MusePrime assets).

## Consequences

- Full legal compliance for bundling pinned `sing-box` with Android `VpnService` in M9 and beyond.
- Compatible with F-Droid and open-source distribution standards.
