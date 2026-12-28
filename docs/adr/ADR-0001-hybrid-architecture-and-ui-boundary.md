# ADR-0001: Hybrid Kotlin/Compose + Rust (UniFFI) Architecture & UI Boundary

- **Status:** Accepted
- **Date:** 2026-12-27

## Context

The reference project (`shihabx01/museprime` @ `v0.9.13`) uses Tauri 2 + Rust + TypeScript/HTML inside a full-app WebView shell. OrbitDesk 1.0 targets Android first with native performance, Apple-grade crystal/liquid glass visual craft, strict Android Keystore security, real `VpnService` integration, and deterministic session isolation.

## Decision

1. **Android UI & Platform Layer (Kotlin + Jetpack Compose + Material 3):**
   - Owns all 20 production screens, adaptive navigation, lifecycle, Room database, DataStore, Android Keystore, `BiometricPrompt`, Android WebView `MULTI_PROFILE`, `VpnService`, notifications, WorkManager, and SAF file access.
   - Native motion uses Compose animation APIs and Rive Android runtime where justified, with mandatory reduced-motion and lifecycle pause support.
2. **Shared Engine Layer (Rust via UniFFI):**
   - Owns domain models, provider capability registry, HTTP/SSE provider adapters, Broadcast/Compare concurrency & cancellation state machines, proxy validation/routing, vault crypto primitives, and log redaction diagnostics.
   - Communicates exclusively over a versioned, typed UniFFI contract (`UNIFFI_CONTRACT_VERSION=1`). No Android UI objects or Room handles cross FFI; Rust never unwinds panics across FFI.
3. **Optional `design-lab/` Boundary:**
   - Web-only visualization libraries (`Three.js`/`R3F`, `PixiJS`, `anime.js`) are never imported into Kotlin or bundled into the production Android runtime. They may exist only in an isolated `design-lab/` workspace for design prototyping.

## Consequences

- Smaller runtime memory footprint and native 60fps scrolling on mid-range ARM64 Android devices compared to a full-app WebView wrapper.
- Clean separation of security boundaries: Keystore & Room stay in Kotlin; protocol parsing, concurrency, and redaction stay memory-safe in Rust.
