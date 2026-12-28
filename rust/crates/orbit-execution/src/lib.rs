//! Deterministic parallel AI execution policy: bounded exponential backoff with jitter,
//! duplicate-request idempotency hashing, and transparent multi-response comparison analysis
//! (agreements, disagreements, missing concepts, and consolidated draft — zero fake scores).

use std::collections::{BTreeMap, BTreeSet};

/// Single provider response input for multi-account comparison.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ComparisonEntryInput {
    pub account_id: String,
    pub account_label: String,
    pub provider_key: String,
    pub response_text: String,
}

/// Per-account difference summary relative to sibling accounts.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AccountComparisonInsight {
    pub account_id: String,
    pub account_label: String,
    pub word_count: u32,
    pub unique_terms: Vec<String>,
    pub missing_consensus_terms: Vec<String>,
}

/// Transparent multi-response comparison result (explicitly omits fabricated accuracy scores).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ComparisonAnalysis {
    pub consensus_terms: Vec<String>,
    pub insights: Vec<AccountComparisonInsight>,
    pub consolidated_markdown: String,
}

/// Compute bounded exponential backoff delay with deterministic jitter (`[0%, 25%]`).
/// Honors upstream `retry_after_ms` when present while clamping strictly to `max_delay_ms`.
pub fn compute_backoff_delay_ms(
    attempt: u32,
    base_delay_ms: u64,
    max_delay_ms: u64,
    retry_after_ms: Option<u64>,
    jitter_seed: u64,
) -> u64 {
    let safe_base = base_delay_ms.clamp(50, 60_000);
    let safe_max = max_delay_ms.max(safe_base).min(300_000);
    let exp_shift = attempt.min(10);
    let exp_delay = safe_base.saturating_mul(1u64 << exp_shift).min(safe_max);
    let floored = match retry_after_ms {
        Some(ra) if ra > 0 => exp_delay.max(ra.min(safe_max)),
        _ => exp_delay,
    };
    // Deterministic 0..=25% jitter using splitmix64 mix on (jitter_seed ^ attempt)
    let mixed =
        splitmix64(jitter_seed.wrapping_add((attempt as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15)));
    let jitter_pct = mixed % 26; // 0..=25%
    let jitter_add = floored.saturating_mul(jitter_pct) / 100;
    floored.saturating_add(jitter_add).min(safe_max)
}

/// Compute a canonical 128-bit hex idempotency key for duplicate-request protection.
/// Normalizes whitespace and sorts target account IDs so identical dispatches produce the same key.
pub fn compute_request_idempotency_key(
    prompt: &str,
    account_ids: &[String],
    file_fingerprint: Option<&str>,
) -> String {
    let mut sorted_accounts: Vec<&str> = account_ids.iter().map(|s| s.trim()).collect();
    sorted_accounts.sort_unstable();
    sorted_accounts.dedup();

    let mut h1: u64 = 0xcbf2_9ce4_8422_2325;
    let mut h2: u64 = 0x8422_2325_cbf2_9ce4;
    let mut feed = |bytes: &[u8]| {
        for &b in bytes {
            h1 ^= b as u64;
            h1 = h1.wrapping_mul(0x0000_0100_0000_01b3);
            h2 ^= (b as u64).wrapping_add(0x55);
            h2 = h2.wrapping_mul(0x0000_0100_0000_01b3);
        }
        h1 ^= 0xff;
        h2 ^= 0xaa;
    };

    for token in prompt.split_whitespace() {
        feed(token.to_ascii_lowercase().as_bytes());
    }
    for acc in sorted_accounts {
        feed(acc.as_bytes());
    }
    if let Some(fp) = file_fingerprint {
        feed(fp.trim().as_bytes());
    }
    format!("idem_{h1:016x}{h2:016x}")
}

/// Analyze 1..N completed responses transparently:
/// - Consensus/agreement key terms appearing in >= 2 responses
/// - Unique key terms per response (divergence/additional coverage)
/// - Missing consensus terms per response
/// - Structured consolidated Markdown synthesis draft (no fabricated numeric accuracy score)
pub fn analyze_response_comparison(entries: &[ComparisonEntryInput]) -> ComparisonAnalysis {
    if entries.is_empty() {
        return ComparisonAnalysis {
            consensus_terms: Vec::new(),
            insights: Vec::new(),
            consolidated_markdown: "No completed responses available to compare.".to_string(),
        };
    }

    let per_entry_terms: Vec<BTreeSet<String>> = entries
        .iter()
        .map(|e| extract_meaningful_terms(&e.response_text))
        .collect();

    let mut term_doc_freq: BTreeMap<String, usize> = BTreeMap::new();
    for terms in &per_entry_terms {
        for t in terms {
            *term_doc_freq.entry(t.clone()).or_insert(0) += 1;
        }
    }

    let min_agree = if entries.len() >= 2 { 2 } else { 1 };
    let mut consensus: Vec<(String, usize)> = term_doc_freq
        .iter()
        .filter(|(_, &count)| count >= min_agree)
        .map(|(term, &count)| (term.clone(), count))
        .collect();
    consensus.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
    let consensus_terms: Vec<String> = consensus.into_iter().take(12).map(|(t, _)| t).collect();
    let consensus_set: BTreeSet<String> = consensus_terms.iter().cloned().collect();

    let mut insights = Vec::with_capacity(entries.len());
    for (idx, entry) in entries.iter().enumerate() {
        let own = &per_entry_terms[idx];
        let unique_terms: Vec<String> = own
            .iter()
            .filter(|t| term_doc_freq.get(*t).copied().unwrap_or(0) == 1)
            .take(8)
            .cloned()
            .collect();
        let missing_consensus: Vec<String> = consensus_set
            .iter()
            .filter(|t| !own.contains(*t))
            .take(8)
            .cloned()
            .collect();
        let words = entry.response_text.split_whitespace().count() as u32;
        insights.push(AccountComparisonInsight {
            account_id: entry.account_id.clone(),
            account_label: entry.account_label.clone(),
            word_count: words,
            unique_terms,
            missing_consensus_terms: missing_consensus,
        });
    }

    let mut md = String::new();
    md.push_str("## Consolidated Multi-Account Synthesis\n\n");
    md.push_str(&format!("- **Compared Responses:** {}\n", entries.len()));
    if !consensus_terms.is_empty() {
        md.push_str(&format!(
            "- **Shared Key Themes (Agreement):** {}\n",
            consensus_terms.join(", ")
        ));
    }
    md.push_str("\n### Per-Account Highlights & Coverage Gaps\n");
    for (entry, insight) in entries.iter().zip(insights.iter()) {
        let lead = first_sentence_or_preview(&entry.response_text, 220);
        md.push_str(&format!(
            "\n- **{} ({})** — {} words\n  - Lead: {}\n",
            entry.account_label, entry.provider_key, insight.word_count, lead
        ));
        if !insight.unique_terms.is_empty() {
            md.push_str(&format!(
                "  - Unique points: {}\n",
                insight.unique_terms.join(", ")
            ));
        }
        if !insight.missing_consensus_terms.is_empty() {
            md.push_str(&format!(
                "  - Missing shared themes: {}\n",
                insight.missing_consensus_terms.join(", ")
            ));
        }
    }

    ComparisonAnalysis {
        consensus_terms,
        insights,
        consolidated_markdown: md,
    }
}

fn splitmix64(mut x: u64) -> u64 {
    x = x.wrapping_add(0x9E37_79B9_7F4A_7C15);
    let mut z = x;
    z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    z ^ (z >> 31)
}

fn extract_meaningful_terms(text: &str) -> BTreeSet<String> {
    const STOPWORDS: &[&str] = &[
        "about", "above", "after", "again", "against", "because", "before", "being", "below",
        "between", "could", "doing", "during", "first", "from", "have", "having", "into", "more",
        "most", "other", "should", "since", "some", "such", "than", "that", "their", "them",
        "then", "there", "these", "they", "this", "those", "through", "under", "very", "what",
        "when", "where", "which", "while", "with", "would", "your",
    ];
    let mut terms = BTreeSet::new();
    for raw in text.split(|c: char| !c.is_alphanumeric()) {
        let lower = raw.to_ascii_lowercase();
        if lower.len() >= 5 && !STOPWORDS.contains(&lower.as_str()) {
            terms.insert(lower);
        }
    }
    terms
}

fn first_sentence_or_preview(text: &str, max_chars: usize) -> String {
    let trimmed = text.trim().replace('\n', " ");
    let compact: String = trimmed.split_whitespace().collect::<Vec<_>>().join(" ");
    if compact.len() <= max_chars {
        compact
    } else {
        let slice: String = compact.chars().take(max_chars).collect();
        format!("{slice}…")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backoff_respects_bounds_retry_after_and_deterministic_jitter() {
        let d0 = compute_backoff_delay_ms(0, 500, 10_000, None, 42);
        assert!((500..=625).contains(&d0));

        let d2 = compute_backoff_delay_ms(2, 500, 10_000, None, 42);
        assert!((2_000..=2_500).contains(&d2));

        let rate_limited = compute_backoff_delay_ms(0, 500, 10_000, Some(6_000), 99);
        assert!((6_000..=7_500).contains(&rate_limited));

        let capped = compute_backoff_delay_ms(12, 500, 10_000, Some(50_000), 7);
        assert_eq!(capped, 10_000);
    }

    #[test]
    fn idempotency_key_is_order_independent_for_accounts_and_whitespace() {
        let k1 = compute_request_idempotency_key(
            "Analyze   proposal  risks",
            &["acc_b".to_string(), "acc_a".to_string()],
            Some("sha256:abc"),
        );
        let k2 = compute_request_idempotency_key(
            "analyze proposal risks",
            &["acc_a".to_string(), "acc_b".to_string()],
            Some("sha256:abc"),
        );
        assert_eq!(k1, k2);
        assert!(k1.starts_with("idem_"));
    }

    #[test]
    fn comparison_extracts_agreements_unique_points_and_missing_themes() {
        let analysis = analyze_response_comparison(&[
            ComparisonEntryInput {
                account_id: "a1".into(),
                account_label: "OpenAI Work".into(),
                provider_key: "openai".into(),
                response_text: "Regulatory compliance and liquidity risks require hedging.".into(),
            },
            ComparisonEntryInput {
                account_id: "a2".into(),
                account_label: "Gemini Work".into(),
                provider_key: "gemini".into(),
                response_text: "Regulatory compliance and supplychain resilience matter.".into(),
            },
        ]);
        assert!(analysis.consensus_terms.contains(&"regulatory".to_string()));
        assert!(analysis.consensus_terms.contains(&"compliance".to_string()));
        assert_eq!(analysis.insights.len(), 2);
        assert!(analysis.insights[0]
            .unique_terms
            .contains(&"liquidity".to_string()));
        assert!(analysis.insights[1]
            .unique_terms
            .contains(&"supplychain".to_string()));
        assert!(analysis
            .consolidated_markdown
            .contains("Consolidated Multi-Account Synthesis"));
    }
}
