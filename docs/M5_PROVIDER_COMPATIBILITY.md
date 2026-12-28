# OrbitDesk 1.0 — M5 Provider Compatibility & Capability Matrix

- **Audit Date:** 2026-12-28
- **Verification Policy:** Every endpoint, authentication scheme, streaming protocol, and capability below was verified against current official provider documentation. **Zero endpoints, model IDs, or private APIs are fabricated.** Unsupported or non-public integration paths are explicitly marked and fail closed.

---

## 1. Authoritative Capability State Definitions

Every registered provider and account MUST expose one of these exact 7 states:

| State | Meaning in OrbitDesk |
| :--- | :--- |
| `available` | Official documented API verified and ready for configured accounts |
| `experimental` | Official API or feature in preview/beta with documented constraints |
| `official_api_only` | Supported strictly via user-supplied official API key (no web automation) |
| `web_session_supported` | Supported via M4-verified `MULTI_PROFILE` isolated WebView session ONLY (automatically degrades to `unsupported` if device lacks `MULTI_PROFILE`) |
| `unsupported` | No permitted official API and WebView isolation unavailable/inapplicable |
| `temporarily_unavailable` | Provider endpoint or upstream service degraded / returning 5xx |
| `authentication_required` | Valid provider configured, awaiting user API key / OAuth / interactive login |

---

## 2. Master Provider Compatibility Matrix

| Provider Key | Display Name | Default Capability State | Verified Official Base Endpoint | Auth Scheme | Streaming Protocol | Model Discovery | Image Input | Native File Upload | Voice / STT | Parallel Auto-Dispatch? |
| :--- | :--- | :--- | :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| `openai` | **OpenAI** | `official_api_only` | `https://api.openai.com/v1/chat/completions` | `Authorization: Bearer <KEY>` | OpenAI SSE (`stream: true`) | `GET /v1/models` | Yes (vision models) | Yes (Files API / base64 PDF) | Yes (`/v1/audio/transcriptions`) | **Yes** |
| `gemini` | **Google Gemini** | `official_api_only` | `https://generativelanguage.googleapis.com/v1beta/models/{model}:streamGenerateContent?alt=sse` | `x-goog-api-key: <KEY>` *(header ONLY — never URL query!)* | Gemini SSE (`alt=sse`) | `GET /v1beta/models` | Yes (inline/File API) | Yes (Gemini File API / PDF) | Yes (multimodal audio) | **Yes** |
| `claude` | **Anthropic Claude** | `official_api_only` | `https://api.anthropic.com/v1/messages` | `x-api-key: <KEY>` + `anthropic-version: 2023-06-01` | Anthropic typed SSE (`content_block_delta`) | `GET /v1/models` | Yes (vision) | Yes (PDF document blocks) | No native STT | **Yes** |
| `deepseek` | **DeepSeek** | `official_api_only` | `https://api.deepseek.com/chat/completions` | `Authorization: Bearer <KEY>` | OpenAI-compatible SSE | `GET /models` | Model-dependent | Local text extraction fallback | No | **Yes** |
| `mistral` | **Mistral AI** | `official_api_only` | `https://api.mistral.ai/v1/chat/completions` | `Authorization: Bearer <KEY>` | OpenAI-compatible SSE | `GET /v1/models` | Yes (Pixtral) | Document/OCR or local text fallback | Model-dependent | **Yes** |
| `qwen` | **Qwen (DashScope)** | `official_api_only` | `https://dashscope-intl.aliyuncs.com/compatible-mode/v1/chat/completions` *(or CN `dashscope.aliyuncs.com`)* | `Authorization: Bearer <KEY>` | OpenAI-compatible SSE | `GET /compatible-mode/v1/models` | Yes (`qwen-vl-*`) | Local text extraction / Files | Model-dependent | **Yes** |
| `meta_ai` | **Meta AI** | `web_session_supported` *(consumer `meta.ai`)* / `official_api_only` *(user-configured Llama partner endpoint)* | Consumer: `https://www.meta.ai/` (isolated WebView ONLY). **Note:** First-party `api.llama.com` was retired by Meta. | Consumer: interactive user login inside M4 isolated profile (zero cookie extraction). API partner: user-supplied `Authorization: Bearer` + partner base URL. | API partner: OpenAI-compatible SSE; Consumer web: interactive only | API partner only | Consumer web (manual) / Llama Vision via partner | Local text extraction on API partners | No public consumer API | **API partner: Yes; Consumer `meta.ai` web: No (manual isolated session only)** |
| `muse_ai` | **Muse AI** | `web_session_supported` *(isolated web)* / `official_api_only` *(user-configured official compatible endpoint)* | No universal public LLM chat API for `muse.ai` (see Section 4 disambiguation). | User-configured official Bearer endpoint OR M4 isolated web session | Compatible SSE if official endpoint configured | Endpoint-dependent | Endpoint-dependent | Endpoint-dependent | Endpoint-dependent | **Only when user configures an official compatible API endpoint** |
| `custom_openai` | **Custom Official API** *(Grok, Perplexity, Groq, Together, OpenRouter, Ollama/vLLM)* | `official_api_only` | User-supplied HTTPS base URL (strictly validated by SSRF/TLS policy; no cleartext outside explicit local dev opt-in) | `Authorization: Bearer <KEY>` | OpenAI-compatible SSE | Optional `GET /models` | Configurable | Local text extraction fallback | Configurable | **Yes** |

---

## 3. Meta AI Dedicated Integration Audit (`provider-meta-ai`)

### Verified Findings (2026-12-28)
1. **Consumer Meta AI (`https://www.meta.ai/`):**
   - Meta AI web chat is a consumer assistant integrated across Meta products. **Meta provides NO official public developer API for consumer `meta.ai` chat.**
   - Unofficial GitHub wrappers rely on scraping private endpoints or extracting session cookies (`datr`, `abra_sess`) — **strictly prohibited by OrbitDesk security rules**.
2. **First-Party Meta Llama API (`api.llama.com`) Retirement:**
   - Meta officially **retired and shut down** its first-party `api.llama.com` hosted API endpoints, focusing on open-weight Llama releases distributed through authorized cloud/inference partners (Groq, Together AI, DeepInfra, Fireworks, AWS Bedrock, Vertex AI, OpenRouter) and self-hosting (`Llama Stack`, vLLM, Ollama).
3. **Permitted OrbitDesk Integration Paths for `provider-meta-ai`:**
   - **Path A — Isolated Consumer Web Session (`web_session_supported`):** Available ONLY when M4 `WebSessionCapability.webSessionsAllowed == true`. Opens `https://www.meta.ai/` strictly inside the account's dedicated opaque Chromium profile (`odp_<32-hex>`). Zero cookie extraction, zero private endpoint automation, zero auto-dispatch spoofing. On devices without `MULTI_PROFILE`, reports `unsupported` honestly.
   - **Path B — Official Llama OpenAI-Compatible Partner Mode (`official_api_only`):** Users who have an official API key from an authorized Llama hosting partner (or self-hosted Llama Stack / vLLM HTTPS endpoint) can bind that official base URL + Bearer key inside `provider-meta-ai` and participate in **Parallel Multi-Account Execution** with streaming SSE and per-account isolation.

---

## 4. Muse AI Dedicated Integration Audit (`provider-muse-ai`)

### Critical Product Disambiguation (Verified 2026-12-28)
The name "Muse" is frequently conflated across three completely separate products:
1. **`muse.ai` (`https://muse.ai/`):** The domain referenced in MusePrime `v0.9.13`'s `providers.rs` is actually an **AI-powered video hosting, transcription, and semantic video search platform** — **NOT** a general-purpose LLM chat API provider.
2. **`MusePrime` (`v0.9.13`):** The desktop Tauri application audited in OrbitDesk M0. Its existence proves multi-account desktop container workflows, **NOT** the existence of a public Muse AI LLM chat API.
3. **Meta Muse Models (`Muse Spark` / `Muse Wonder` via Meta Model API) & Independent SaaS Wrappers:** Separate developer/inference platforms requiring authorized `MODEL_API_KEY` credentials and their specific documented base URLs.

### Permitted OrbitDesk Integration Paths for `provider-muse-ai`
- **Honest Capability Disclosure:** `provider-muse-ai` explicitly distinguishes itself from `MusePrime` and `muse.ai` video hosting in the Provider Details UI.
- **Path A — Official Compatible Model API (`official_api_only`):** Extensible adapter accepting an authorized user-configured official HTTPS endpoint + Bearer API key (`MODEL_API_KEY`) for OpenAI-compatible chat/streaming when the user holds official access. Never hardcodes unverified or private endpoints.
- **Path B — Isolated Web Session (`web_session_supported`):** On M4-verified `MULTI_PROFILE` devices only, allows launching a user-configured authorized Muse web workspace URL inside its isolated `odp_<32-hex>` profile. Fails closed to `unsupported` if `MULTI_PROFILE` is unavailable.
- **Future Extensibility:** Adapter interface is isolated in its own `MuseAiProviderAdapter` class so if a dedicated first-party public Muse Chat API specification is published later, only that adapter needs updating without changing registry, database, or execution engine contracts.

---

## 5. Security Rules Enforced Across All Providers
1. **No API keys in URLs:** Gemini MUST send `x-goog-api-key` in HTTP headers (never `?key=...`) so keys never enter proxies, WebViews, crash dumps, or logs.
2. **TLS Fail-Closed:** All official API adapters enforce HTTPS (`cleartextTrafficPermitted="false"`).
3. **Redacted Error Normalization:** Provider HTTP 401/403/429/5xx responses are normalized into typed `ProviderError` variants (`AuthExpired`, `RateLimited(retryAfterMs)`, `QuotaExceeded`, `UnsupportedCapability`, `NetworkError`, `ProviderUnavailable`, `Cancelled`) and scrubbed through Rust `orbit-diagnostics` before logging or UI display.
4. **Partial Failure Isolation:** An unsupported, rate-limited, or failed provider/account NEVER blocks or cancels sibling accounts during parallel execution.
