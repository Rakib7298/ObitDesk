# OrbitDesk 1.0 — M5.3 Parallel Multi-Account AI Execution Engine & File Analysis

- **Phase:** `M5.3 — Multi-Account Execution Engine`
- **Modules:** `rust/crates/orbit-execution` (exported via `orbit-uniffi`) + `:feature:execution` (`android/feature/execution`) + `:app` live workflows

## 1. Bounded Concurrency & Queueing Architecture
- **No Unbounded Parallel Dispatch:** Every multi-account run enforces three nested concurrency boundaries inside `ParallelAiExecutionEngine`:
  1. **Per-Account Serialized Queue (`Mutex` per `accountId`):** Guarantees a single account never runs overlapping requests.
  2. **Global Concurrency Ceiling (`Semaphore(config.maxGlobalConcurrency)` — default `4`):** Bounds mobile memory, sockets, and CPU.
  3. **Per-Provider Concurrency Ceiling (`Semaphore(config.maxPerProviderConcurrency)` — default `2`):** Prevents triggering provider-wide burst rate limits.
- **Duplicate Request Protection:** Rust `compute_request_idempotency_key()` computes an order-independent canonical key over normalized prompt + sorted account IDs + file digest, rejecting accidental double submissions within `duplicateWindowMs`.
- **Bounded Retries with Jittered Exponential Backoff:** Rust `compute_backoff_delay_ms()` honors HTTP 429 `Retry-After` headers and applies deterministic `[0%, 25%]` jitter capped at `maxBackoffMs`.
- **Partial Failure Isolation:** Unsupported accounts (e.g., consumer `Meta AI` / `Muse AI` without API partner endpoint), paused accounts, or HTTP 401/429/5xx failures transition only that account's card (`UNSUPPORTED`/`FAILED`) while sibling accounts finish streaming normally (`ExecutionRunStatus.PARTIAL_SUCCESS`).
- **Cancellation & Persistence:** Supports per-account (`cancelAccountTask`) and whole-run (`cancelExecution`) cancellation, persisting runs & outputs into Room `tasks` and `task_targets`, plus one-tap **Pin** and **Save to Notes** (`NoteDao`).

## 2. Transparent Response Comparison (Zero Fabricated Accuracy Scores)
- Rust `analyze_response_comparison()` analyzes completed responses strictly on observable textual overlap:
  - **Shared Themes (Agreements):** Meaningful terms corroborated across `>= 2` sibling responses.
  - **Unique Points (Divergences):** Per-account concepts not mentioned by siblings.
  - **Missing Coverage:** Shared themes omitted by a given response.
  - **Consolidated Synthesis Draft:** Structured Markdown overview ready to copy or save to Notes.

## 3. Explicit-Consent AI File Analysis (`AiFileAnalysisCoordinator`)
- Validates file size (`<= 15 MB`), sanitizes filenames, and inspects **magic bytes** (blocking spoofed ELF/PE/EXE/DEX payloads regardless of extension).
- Evaluates each target account's `supportsFileUpload` / `supportsImageInput` capability and offers local text extraction (`TXT`, `CSV`, `JSON`, `MD`, uncompressed PDF text operators) for providers without native file upload.
- **Fail-Closed Consent Gate:** `buildConsentedPrompt()` rejects transmission (`ERR_EXTERNAL_FILE_CONSENT_REQUIRED`, `ERR_CONSENT_FILE_MISMATCH`, `ERR_CONSENT_ACCOUNT_MISMATCH`) unless the user explicitly confirms the exact file SHA-256 and target accounts. Audit logs record only MIME type, byte size, and account count — never file contents.
