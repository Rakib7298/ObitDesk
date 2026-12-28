# OrbitDesk 1.0 — M5.2 Multi-Account & Provider Registry Engine

- **Phase:** `M5.2 — Provider Registry and Account Manager`
- **Module:** `:feature:providers` (`android/feature/providers`)
- **Wired Into:** `:app` (`OrbitDeskApplication`, `MainActivity`, `OrbitNavHost`, `ProvidersAndAccountsScreens`)

## 1. Provider Registry & Adapter Architecture
- **Interface:** `AiProviderAdapter` (`android/feature/providers/src/main/java/com/orbitdesk/feature/providers/adapter/AiProviderAdapter.kt`)
  - Standardized contract for identification, live capability discovery, authentication validation, model discovery, streaming submission (`Flow<AiStreamChunk>`), quota inspection, and HTTP error normalization.
- **Registered Providers (9 Built-In Categories):**
  1. `OpenAiProviderAdapter` (`openai` — `https://api.openai.com/v1`)
  2. `GeminiProviderAdapter` (`gemini` — `https://generativelanguage.googleapis.com/v1beta`, strictly header-only `x-goog-api-key`)
  3. `ClaudeProviderAdapter` (`claude` — `https://api.anthropic.com/v1`, `x-api-key` + `anthropic-version: 2023-06-01`, typed SSE)
  4. `DeepSeekProviderAdapter` (`deepseek` — `https://api.deepseek.com`)
  5. `MistralProviderAdapter` (`mistral` — `https://api.mistral.ai/v1`)
  6. `QwenProviderAdapter` (`qwen` — `https://dashscope-intl.aliyuncs.com/compatible-mode/v1`)
  7. `MetaAiProviderAdapter` (`meta_ai` — truthful consumer `web_session_supported` gated on M4 `MULTI_PROFILE` OR user-configured authorized Llama OpenAI-compatible partner endpoint)
  8. `MuseAiProviderAdapter` (`muse_ai` — truthfully disambiguated from `MusePrime v0.9.13` and `muse.ai` video hosting; M4 isolated web session OR user-configured official compatible endpoint)
  9. `CustomOpenAiProviderAdapter` (`custom_openai` — configurable official OpenAI-compatible endpoints)

## 2. Multi-Account Management & Lifecycle
- **Unlimited Accounts Per Provider:** Backed by Room `v3` `accounts` table with zero hardcoded account caps.
- **Lifecycle State Machine (`AccountLifecycleState`):**
  - Core path: `DISCONNECTED → AUTHENTICATING → CONNECTED → BUSY → CONNECTED`
  - Extended states: `PAUSED`, `RATE_LIMITED`, `AUTH_EXPIRED`, `ERROR`, `UNSUPPORTED`, `REMOVING`
- **Startup Crash/Restart Recovery:** `MultiAccountManager.reconcileAfterProcessRestart()` completes interrupted `REMOVING` deletions, resets interrupted `AUTHENTICATING` to `DISCONNECTED` (`ERR_AUTH_INTERRUPTED`), restores interrupted `BUSY` to `CONNECTED`, and marks expired tokens (`auth_expires_at_ms <= now`) as `AUTH_EXPIRED`.
- **Credential Isolation:** `KeystoreAccountCredentialStore` encrypts API keys via M3 `OrbitSecretVault` (Android Keystore AES-256-GCM) and stores only the opaque `vaultKeyId` in `accounts.credential_secret_id`. Zero plaintext credentials enter Room, logs, or `exportNonSecretConfigurationJson()`.
- **Coordinated Deletion:** `MultiAccountManager.removeAccount()` transitions to `REMOVING`, deletes the Keystore vault blob, invokes M4 `WebSessionManager.removeAccountProfile(accountId)`, and removes the Room row.
