# :platform:webview

## Responsibility
Production-oriented, fail-closed Android WebView multi-profile session isolation engine (`androidx.webkit:webkit:1.18.0`).

## Architecture Packages
- `capability/`: Runtime `WebViewFeature.MULTI_PROFILE` and WebView provider version detection (fail closed on unsupported/outdated providers; zero legacy cookie fallback).
- `profile/`: Opaque profile handle generation (`odp_<32-hex>`), strict bidirectional ownership validation against Room `session_profiles`, and lifecycle-safe profile deletion.
- `session/`: `Mutex`-serialized 10-step account switching, post-attach profile assertion (`WebViewCompat.getProfile`), and `IsolatedWebViewHost`.
- `lifecycle/`: Startup/reboot/force-stop/provider-upgrade reconciliation and renderer crash recovery.
- `security/`: Strict `WebNavigationGuard`, hardened `StrictWebViewConfigurator`, and fail-closed `SslFailClosedHandler`.
- `diagnostics/`: All 11 mandatory redacted session audit events routed through Rust `orbit-diagnostics` redaction into Room `audit_events`.
- `testing/`: Cross-account isolation marker contracts and automated verification harness.

## Test Commands
```bash
cd android && ./gradlew :platform:webview:testDebugUnitTest :platform:webview:lintDebug :platform:webview:assembleDebugAndroidTest
```
