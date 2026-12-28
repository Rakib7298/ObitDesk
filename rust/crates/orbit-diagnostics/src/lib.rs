//! Portable diagnostics and centralized secret redaction for OrbitDesk.
//!
//! Ensures API keys, Bearer tokens, cookies, proxy credentials, and sensitive fields
//! are never emitted verbatim to logs, crash dumps, or user-visible diagnostics.

const REDACTED: &str = "[REDACTED]";

/// Redact common secret patterns (Bearer tokens, API keys, proxy credentials, cookies,
/// and sensitive key-value pairs) from diagnostic strings without allocating regex engines.
pub fn redact_secrets(input: &str) -> String {
    let step1 = redact_url_credentials_and_fragments(input);
    let step2 = redact_header_or_kv_lines(&step1);
    let step3 = redact_inline_kv_secrets(&step2);
    redact_known_token_prefixes(&step3)
}

fn redact_url_credentials_and_fragments(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(scheme_pos) = rest.find("://") {
        let after_scheme_idx = scheme_pos + 3;
        out.push_str(&rest[..after_scheme_idx]);
        let after_scheme = &rest[after_scheme_idx..];

        // Find end of authority segment (first '/', '?', '#', whitespace, quote, or end).
        let authority_end = after_scheme
            .find(|c: char| {
                c == '/' || c == '?' || c == '#' || c.is_whitespace() || c == '"' || c == '\''
            })
            .unwrap_or(after_scheme.len());
        let authority = &after_scheme[..authority_end];

        if let Some(at_pos) = authority.rfind('@') {
            out.push_str(REDACTED);
            out.push('@');
            out.push_str(&authority[at_pos + 1..]);
        } else {
            out.push_str(authority);
        }

        // Now inspect remainder of this URL up to whitespace/quote to scrub ?query and #fragment.
        let after_authority = &after_scheme[authority_end..];
        let url_tail_end = after_authority
            .find(|c: char| c.is_whitespace() || c == '"' || c == '\'' || c == ')' || c == ']')
            .unwrap_or(after_authority.len());
        let url_tail = &after_authority[..url_tail_end];

        if let Some(q_or_h) = url_tail.find(['?', '#']) {
            out.push_str(&url_tail[..q_or_h]);
            let delim = url_tail.as_bytes()[q_or_h] as char;
            out.push(delim);
            out.push_str(if delim == '?' {
                "[REDACTED_QUERY]"
            } else {
                "[REDACTED_FRAGMENT]"
            });
        } else {
            out.push_str(url_tail);
        }
        rest = &after_authority[url_tail_end..];
    }
    out.push_str(rest);
    out
}

fn redact_inline_kv_secrets(input: &str) -> String {
    const KEYS: &[&str] = &[
        "access_token=",
        "id_token=",
        "refresh_token=",
        "api_key=",
        "password=",
        "passwd=",
        "secret=",
        "session=",
        "token=",
        "sid=",
    ];
    let mut result = input.to_string();
    for key in KEYS {
        let mut search_from = 0;
        loop {
            let lower = result.to_ascii_lowercase();
            let Some(rel_idx) = lower[search_from..].find(key) else {
                break;
            };
            let key_start = search_from + rel_idx;
            let val_start = key_start + key.len();
            if result[val_start..].starts_with(REDACTED) {
                search_from = val_start + REDACTED.len();
                continue;
            }
            let val_len = result[val_start..]
                .find(|c: char| {
                    c.is_whitespace()
                        || c == '&'
                        || c == ';'
                        || c == ','
                        || c == '"'
                        || c == '\''
                        || c == ')'
                })
                .unwrap_or(result.len() - val_start);
            if val_len == 0 {
                search_from = val_start;
                continue;
            }
            result.replace_range(val_start..val_start + val_len, REDACTED);
            search_from = val_start + REDACTED.len();
        }
    }
    result
}

fn redact_header_or_kv_lines(input: &str) -> String {
    let mut lines_out = Vec::new();
    for line in input.split('\n') {
        lines_out.push(redact_line_sensitive_headers(line));
    }
    lines_out.join("\n")
}

fn redact_line_sensitive_headers(line: &str) -> String {
    let lower = line.to_ascii_lowercase();
    for header in [
        "authorization:",
        "cookie:",
        "set-cookie:",
        "x-api-key:",
        "proxy-authorization:",
    ] {
        if let Some(idx) = lower.find(header) {
            let prefix_end = idx + header.len();
            let mut res = String::with_capacity(prefix_end + 1 + REDACTED.len());
            res.push_str(&line[..prefix_end]);
            res.push(' ');
            res.push_str(REDACTED);
            return res;
        }
    }

    // Also scrub inline `Bearer <token>` occurrences.
    let mut result = line.to_string();
    loop {
        let lower_cur = result.to_ascii_lowercase();
        let Some(pos) = lower_cur.find("bearer ") else {
            break;
        };
        let token_start = pos + "bearer ".len();
        if result[token_start..].starts_with(REDACTED) {
            break;
        }
        let token_len = result[token_start..]
            .find(|c: char| c.is_whitespace() || c == '"' || c == '\'' || c == ',' || c == ';')
            .unwrap_or(result.len() - token_start);
        if token_len == 0 {
            break;
        }
        result.replace_range(token_start..token_start + token_len, REDACTED);
    }
    result
}

fn redact_known_token_prefixes(input: &str) -> String {
    const PREFIXES: &[&str] = &["sk-proj-", "sk-ant-", "sk-", "AIza", "xai-", "pplx-"];
    let mut result = input.to_string();

    for prefix in PREFIXES {
        let mut search_from = 0;
        while let Some(rel_idx) = result[search_from..].find(prefix) {
            let start = search_from + rel_idx;
            let after_prefix = start + prefix.len();
            let token_tail_len = result[after_prefix..]
                .find(|c: char| !(c.is_ascii_alphanumeric() || c == '_' || c == '-' || c == '.'))
                .unwrap_or(result.len() - after_prefix);

            // Require minimum secret length after prefix to avoid false positives on prose words.
            if token_tail_len >= 12 {
                let end = after_prefix + token_tail_len;
                result.replace_range(start..end, REDACTED);
                search_from = start + REDACTED.len();
            } else {
                search_from = after_prefix;
            }
        }
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn redacts_proxy_credentials_in_urls() {
        let raw = "Connecting via socks5://alice:s3cr3tPass@proxy.example.com:1080/path";
        let scrubbed = redact_secrets(raw);
        assert_eq!(
            scrubbed,
            "Connecting via socks5://[REDACTED]@proxy.example.com:1080/path"
        );
        assert!(!scrubbed.contains("s3cr3tPass"));
    }

    #[test]
    fn redacts_bearer_and_api_keys_and_cookies() {
        let raw = "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig\n\
                   Cookie: session=abc123; __Secure-1PSID=secret\n\
                   openai key sk-proj-1234567890abcdef1234567890\n\
                   anthropic key sk-ant-api03-abcdef1234567890\n\
                   gemini key AIzaSyD1234567890abcdef12345";
        let scrubbed = redact_secrets(raw);
        assert!(!scrubbed.contains("eyJhbGciOiJIUzI1NiJ9"));
        assert!(!scrubbed.contains("abc123"));
        assert!(!scrubbed.contains("sk-proj-1234567890"));
        assert!(!scrubbed.contains("sk-ant-api03"));
        assert!(!scrubbed.contains("AIzaSyD1234567890"));
        assert!(scrubbed.contains("[REDACTED]"));
    }

    #[test]
    fn preserves_normal_diagnostic_text() {
        let raw = "OrbitDesk v1.0.0 engine healthy on aarch64/android (latency 12ms)";
        assert_eq!(redact_secrets(raw), raw);
    }

    #[test]
    fn redacts_url_fragments_queries_and_inline_kv_secrets() {
        let raw =
            "Callback https://muse.ai/cb#access_token=eyJhbGciOiJIUzI1NiJ9&id_token=topsecret \
                   url2 https://muse.ai/auth?code=abc999 \
                   extra sid=sess_secret_42 password=hunter2";
        let scrubbed = redact_secrets(raw);
        assert!(!scrubbed.contains("eyJhbGciOiJIUzI1NiJ9"));
        assert!(!scrubbed.contains("topsecret"));
        assert!(!scrubbed.contains("abc999"));
        assert!(!scrubbed.contains("sess_secret_42"));
        assert!(!scrubbed.contains("hunter2"));
        assert!(scrubbed.contains("#[REDACTED_FRAGMENT]"));
        assert!(scrubbed.contains("?[REDACTED_QUERY]"));
    }
}
