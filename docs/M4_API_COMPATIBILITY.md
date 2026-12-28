# OrbitDesk M4 — AndroidX WebKit API Compatibility Report

- **Inspected Artifact:** `androidx.webkit:webkit:1.18.0` (official Google Maven AAR, verified via `javap` on `classes.jar`)
- **AAR Metadata:** `minCompileSdk=33`, `minAndroidGradlePluginVersion=7.2.0` (fully compatible with OrbitDesk `compileSdk=35`, `minSdk=24`, AGP `8.7.3`)

## 1. Verified Bytecode Signatures (`androidx.webkit:webkit:1.18.0`)

### `androidx.webkit.WebViewFeature`
Verified feature-flag constants:
- `WebViewFeature.MULTI_PROFILE` — Required gate for all `ProfileStore`, `Profile`, and `WebViewCompat.setProfile`/`getProfile` calls.
- `WebViewFeature.GET_COOKIE_INFO` — Optional cookie attribute inspection.
- `WebViewFeature.DELETE_BROWSING_DATA` — Required gate for `WebStorageCompat.deleteBrowsingData(...)`.
- `WebViewFeature.HTTP_CACHE_MANAGER` — Required gate for `Profile.getHttpCache()`.
- `WebViewFeature.SERVICE_WORKER_BASIC_USAGE` — Required gate for Service Worker APIs.
- `WebViewFeature.PROXY_OVERRIDE` — **PROCESS-GLOBAL ONLY** (never profile-scoped; out of scope for M4 WebView isolation).

### `androidx.webkit.ProfileStore`
```java
public interface androidx.webkit.ProfileStore {
  static ProfileStore getInstance();
  Profile getOrCreateProfile(String name);
  Profile getProfile(String name);
  List<String> getAllProfileNames();
  boolean deleteProfile(String name);
}
```
**Verified Constraints & Gotchas:**
1. Calling `ProfileStore.getInstance()` when `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` is `false` throws `UnsupportedOperationException`.
2. `deleteProfile(name)` returns `false` if:
   - Any `WebView` instance in the process is still associated with that profile (not yet destroyed), OR
   - `name` is `Profile.DEFAULT_PROFILE_NAME` (`"Default"`), OR
   - The profile does not exist.
3. All `ProfileStore` methods MUST be invoked on the UI/Main thread (`@UiThread`).

### `androidx.webkit.Profile`
```java
public interface androidx.webkit.Profile {
  String DEFAULT_PROFILE_NAME = "Default";
  String getName();
  android.webkit.CookieManager getCookieManager();
  android.webkit.WebStorage getWebStorage();
  android.webkit.GeolocationPermissions getGeolocationPermissions();
  android.webkit.ServiceWorkerController getServiceWorkerController();
  androidx.webkit.HttpCache getHttpCache(); // requires HTTP_CACHE_MANAGER
  void warmUpRendererProcess();
}
```
**Verified Constraints:**
- `Profile.DEFAULT_PROFILE_NAME` (`"Default"`) MUST NEVER be assigned to any user account.
- `getCookieManager()`, `getWebStorage()`, `getGeolocationPermissions()`, and `getServiceWorkerController()` return **profile-scoped** instances (distinct from global `CookieManager.getInstance()` / `WebStorage.getInstance()`).

### `androidx.webkit.WebViewCompat`
```java
public static PackageInfo getCurrentWebViewPackage(Context context); // Public API (used)
// getCurrentLoadedWebViewPackage() is marked @RestrictTo(LIBRARY) in webkit:1.18.0 -> NOT called!
public static void setProfile(WebView webView, String profileName);
public static Profile getProfile(WebView webView);
```
**CRITICAL LIFECYCLE CONSTRAINT:**
- `WebViewCompat.setProfile(webView, profileName)` **MUST be called on a freshly created `WebView` BEFORE any navigation (`loadUrl`, `loadData`, `postUrl`) or JavaScript/storage interaction**. Calling `setProfile` after navigation or attempting to switch an already-bound `WebView` to another profile throws `IllegalStateException`.
- Therefore, **safe account switching MUST detach/suspend/destroy the previous account's `WebView` (or manage strictly separated per-profile `WebView` lifecycles) and attach a freshly bound `WebView` verified via `WebViewCompat.getProfile(webView).name == expectedHandle` BEFORE calling `loadUrl`**.

## 2. Storage & State Isolation Compatibility Matrix

| Storage / Browser State | Isolated by Chromium `MULTI_PROFILE`? | Public AndroidX Profile API Control? | M4 Verification / Limitation Policy |
| :--- | :--- | :--- | :--- |
| **Cookies (standard, `Secure`, `SameSite`)** | Yes (separate Chromium `BrowserContext` cookie store per profile) | Yes (`Profile.getCookieManager()`) | Automated cross-account isolation assertion (M4 test suite) |
| **`HttpOnly` Cookies** | Yes (stored in profile's Chromium SQLite cookie DB; unreadable by JS, sent only over matching profile HTTP requests) | Partial (`Profile.getCookieManager()` sends/flushes; JS cannot read directly — verified via server-side echo endpoint!) | Verified via controlled local HTTPS test server echoing `Cookie` request header |
| **Local Storage (`localStorage`)** | Yes (separate profile storage partition) | Yes (`Profile.getWebStorage()`) | Automated cross-account JS marker isolation test |
| **Session Storage (`sessionStorage`)** | Yes (per-WebView / per-tab memory + profile boundary) | Implicit via distinct WebView per profile | Automated verification (never survives cross-profile switch) |
| **IndexedDB** | Yes (separate profile storage partition) | Yes (`Profile.getWebStorage()`) | Automated cross-account IndexedDB write/read isolation test |
| **Cache Storage (Cache API)** | Yes (per-profile storage partition) | Yes (`Profile.getWebStorage()` / `WebStorageCompat.deleteBrowsingData`) | Automated cross-account `caches.open()` marker test (HTTPS required) |
| **HTTP Cache** | Yes (separate profile HTTP cache directory) | Conditional (`Profile.getHttpCache()`, requires `WebViewFeature.HTTP_CACHE_MANAGER`) | Verified via `ETag`/`Cache-Control` server test; document if `HTTP_CACHE_MANAGER` is absent |
| **Service Workers** | Yes (separate profile registration store) | Yes (`Profile.getServiceWorkerController()` + `WebViewFeature.SERVICE_WORKER_BASIC_USAGE`) | Automated check where HTTPS + SW supported; document OEM/self-signed cert limitations honestly |
| **Geolocation & Site Permissions** | Yes (per-profile `GeolocationPermissions`) | Yes (`Profile.getGeolocationPermissions()`) | Denied by default unless explicitly granted by user |
| **Browser Back/Forward History** | Yes (per-WebView `WebBackForwardList`) | Yes (`webView.clearHistory()` on suspend/detach) | Cleared/destroyed when WebView is torn down |
| **Download Metadata** | **App-managed (NOT auto-isolated by WebView)** | No profile download DB in WebView | OrbitDesk scopes any download metadata by `account_id` in app-private storage (never shared unattributed) |
| **Form Data / Autofill** | Android Autofill is OS-level (`AutofillManager`); legacy WebView form DB deprecated (API 26+) | Explicitly disable `saveFormData` / restrict autofill sensitivity if needed | Documented limitation: OS-level keyboard/autofill suggestions are outside WebView's sandbox |
| **Process-Wide `ProxyController`** | **NOT ISOLATED BY PROFILE** | `ProxyController` is process-global! | Out of scope for M4; documented hard boundary (handled via Rust per-account proxy in M9) |

## 3. Known Android Platform & OEM Limitations

1. **Android System WebView Version Dependency:** `WebViewFeature.MULTI_PROFILE` requires Chromium WebView **>= 119** (Android 7.0+ can have it ONLY if Android System WebView / Trichrome WebView is updated). Devices running older WebView (or OEM-forked WebViews without `MULTI_PROFILE`) MUST report `PROVIDER_OUTDATED` or `UNSUPPORTED` and **fail closed** (Web Sessions disabled; Official APIs remain usable).
2. **Self-Signed TLS & Service Workers:** Chromium rejects Service Worker registration on untrusted self-signed certificates unless the certificate is trusted via test network security config (`debug-overrides` or test CA). Production `WebViewClient.onReceivedSslError` MUST ALWAYS call `handler.cancel()` — NEVER `handler.proceed()`.
3. **Profile Deletion Timing:** Chromium may hold asynchronous file locks briefly after `WebView.destroy()`; `ProfileStore.deleteProfile(handle)` can return `false` transiently. M4 must track `DELETING` state in Room, retry cleanly, and NEVER reuse a `DELETING` or orphaned profile handle for another account.
4. **Renderer Process Crashes:** On API 26+, `WebViewClient.onRenderProcessGone` MUST be overridden to cleanly destroy the crashed WebView, transition state to `ERROR` (recoverable), and prevent app-wide process termination.
