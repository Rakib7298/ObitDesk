# OrbitDesk M4 — Security & Isolation Test Plan

## 1. Automated JVM Security Contract Tests (`:platform:webview:testDebugUnitTest`)

Located at `android/platform/webview/src/test/java/com/orbitdesk/platform/webview/WebSessionIsolationSecurityTest.kt`:

| Test Case | Security Invariant Verified |
| :--- | :--- |
| `capabilityDetectorReportsAllSixStatesTruthfullyAndRevalidatesOnProviderChange` | Verifies truthful detection across `UNKNOWN`, `PROVIDER_OUTDATED`, `UNSUPPORTED`, `API_MISSING`, `INITIALIZATION_FAILED`, `SUPPORTED`, plus automatic cache invalidation on provider version change |
| `unsupportedDeviceFailsClosedWithZeroProfileCreationOrFallback` | Confirms profile creation and switching are denied when `MULTI_PROFILE` is unavailable, `ProfileStore` remains untouched, `CAPABILITY_UNAVAILABLE` is logged |
| `opaqueProfileHandlesRejectPiiTokensAndDefaultProfileName` | Rejects `"Default"`, emails, API keys, and non-opaque strings |
| `tenStepSwitchDestroysPreviousViewBeforeAttachingDestinationAndSurvivesRandomizedSwitching` | Verifies strict `suspend -> destroy -> attach -> load` ordering plus 50 randomized rapid A↔B switches with zero cross-profile state bleed |
| `simultaneousInitializationOnSameAccountProducesSingleOpaqueProfile` | 8 concurrent `async` init calls on `ACCOUNT_A` produce exactly 1 opaque handle and 1 `ProfileStore` entry |
| `ownershipTamperingAndCrossAccountHandleAttachmentFailClosed` | Rejects mismatched handle ownership and simulated compromised WebView binding; destroys compromised WebView immediately |
| `deletingAccountDuringActiveBrowsingTearsDownViewAndPreservesOtherAccount` | Removes active `ACCOUNT_A`, verifies WebView torn down and `ProfileStore` deleted while `ACCOUNT_B` remains intact |
| `reconcilerRecoversInterruptedInitRetriesDeletingAndQuarantinesOrphansWithoutReassignment` | Recovers `INITIALIZING -> ERROR`, completes `DELETING`, detects provider upgrade, quarantines orphan handles so new accounts NEVER receive them |
| `rendererTerminationTransitionsActiveProfileToSafeErrorState` | Simulates WebView renderer crash (`onRenderProcessGone`) without app crash |
| `navigationGuardBlocksUntrustedOriginsAndDangerousSchemes` | Blocks `http://`, `file://`, `javascript:`, and unlisted hosts while permitting allowlisted HTTPS subdomains |
| `auditLoggerRedactsCookiesBearerTokensAndQueryStrings` | Confirms zero secret/cookie/query-string leakage in diagnostic audit logs |
| `crossAccountIsolationAssertionsDetectAnyForeignMarkerLeakage` | Verifies `IsolationSecurityAssertions` flags foreign `Cookie`, `HttpOnly`, `localStorage`, `sessionStorage`, `IndexedDB`, `Cache Storage`, or profile handle |

## 2. Database Non-Destructive Migration Tests (`:core:database`)

- `OrbitDatabaseSchemaContractTest` (JVM): verifies exported Room `2.json` retains exact 14 approved tables, foreign keys, indexes, zero raw secret columns, and `MIGRATION_1_2` registration.
- `OrbitDatabaseMigrationTest` (`androidTest` with `MigrationTestHelper`): creates real v1 SQLite DB with `providers`, `accounts`, `session_profiles`, runs `MIGRATION_1_2`, validates v2 schema & row preservation.

## 3. On-Device Real AndroidX WebView `MULTI_PROFILE` Instrumentation Suite (`:platform:webview:androidTest`)

Located at `android/platform/webview/src/androidTest/java/com/orbitdesk/platform/webview/MultiProfileWebViewInstrumentationTest.kt`:

- Spins up local loopback server (`127.0.0.1:<ephemeral>`) issuing standard `SameSite=Lax` cookies AND `HttpOnly` cookies, plus echoing received `Cookie` headers on `/probe`.
- Generates unique random per-run markers (`IsolationMarkerSet.generateRandom`) for `ACCOUNT_A` and `ACCOUNT_B`.
- Executes full lifecycle:
  1. Runtime capability check (fail-closed assertion if device lacks `MULTI_PROFILE`).
  2. Create opaque profiles A & B via `ProfileStore`.
  3. Seed markers into A (`Cookie`, `HttpOnly`, `localStorage`, `sessionStorage`, `IndexedDB`).
  4. Seed markers into B.
  5. Switch to B -> assert ZERO A markers visible and all B markers intact.
  6. Switch to A (fresh WebView simulating Activity recreation / process restart) -> assert ZERO B markers visible and all A markers intact.
  7. Delete Profile A -> verify `ProfileStore.deleteProfile` succeeds and B remains completely intact.
- **Note on HTTPS/TLS & Cache Storage / Service Workers:** Self-signed TLS certificates are rejected by production fail-closed TLS policy (`SslFailClosedHandler.cancel()`). Therefore, automated CI/instrumentation on loopback validates `Cookie`, `HttpOnly`, `SameSite`, `localStorage`, `sessionStorage`, and `IndexedDB` over loopback, while `Secure` cookie + `Cache Storage` + `Service Worker` verification requires a device/emulator with trusted test-CA HTTPS (`network_security_config` debug-overrides in an instrumentation test manifest) — documented explicitly in `M4_API_COMPATIBILITY.md` and `M4_RELEASE_GATE.md`.
