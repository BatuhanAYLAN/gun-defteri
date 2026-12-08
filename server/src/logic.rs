//! Sunucu kuralları: Cloudflare'dan bağımsız, doğrudan test edilebilir.

use serde::{Deserialize, Serialize};
use serde_json::Value;

/// Kısa şifreyle sunucu hiç çalışmaz.
pub const MIN_KEY_LEN: usize = 12;
/// Durable Object tek kayıt sınırının (2 MB) altında kalır.
pub const MAX_BYTES: usize = 1_900_000;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
pub struct Doc {
    pub rev: u64,
    pub data: Value,
}

#[derive(Debug, PartialEq)]
pub enum PushError {
    /// Gönderen eski sürümden yola çıkmış.
    Conflict,
    Invalid,
}

pub fn authorized(header: Option<&str>, secret: &str) -> bool {
    if secret.len() < MIN_KEY_LEN {
        return false;
    }
    let Some(given) = header.and_then(|h| h.strip_prefix("Bearer ")) else {
        return false;
    };
    // Süre, eşleşen karakter sayısını ele vermesin.
    given.len() == secret.len()
        && given.bytes().zip(secret.bytes()).fold(0u8, |acc, (a, b)| acc | (a ^ b)) == 0
}

pub fn push(current: &Doc, incoming: Doc) -> Result<Doc, PushError> {
    let shaped = incoming.data["days"].is_object() && incoming.data["history"].is_array();
    if !shaped || incoming.data.to_string().len() > MAX_BYTES {
        return Err(PushError::Invalid);
    }
    if incoming.rev != current.rev {
        return Err(PushError::Conflict);
    }
    Ok(Doc { rev: current.rev + 1, data: incoming.data })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const KEY: &str = "uzun-bir-test-anahtari";

    fn doc(rev: u64) -> Doc {
        Doc { rev, data: json!({"days": {}, "history": []}) }
    }

    #[test]
    fn accepts_only_the_exact_bearer_key() {
        assert!(authorized(Some("Bearer uzun-bir-test-anahtari"), KEY));
        assert!(!authorized(Some("Bearer uzun-bir-test-anahtarX"), KEY));
        assert!(!authorized(Some("Bearer uzun-bir-test-anahtari2"), KEY));
        assert!(!authorized(Some("uzun-bir-test-anahtari"), KEY));
        assert!(!authorized(None, KEY));
    }

    #[test]
    fn rejects_everything_when_server_key_is_short() {
        assert!(!authorized(Some("Bearer kisa"), "kisa"));
        assert!(!authorized(Some("Bearer "), ""));
    }

    #[test]
    fn push_on_current_revision_advances_it() {
        assert_eq!(push(&doc(3), doc(3)).unwrap().rev, 4);
    }

    #[test]
    fn push_on_stale_or_future_revision_conflicts() {
        assert_eq!(push(&doc(3), doc(2)), Err(PushError::Conflict));
        assert_eq!(push(&doc(3), doc(4)), Err(PushError::Conflict));
    }

    #[test]
    fn push_rejects_wrong_shape_and_oversize() {
        let bad = Doc { rev: 0, data: json!({"days": []}) };
        assert_eq!(push(&Doc::default(), bad), Err(PushError::Invalid));
        let big = Doc { rev: 0, data: json!({"days": {"x": "a".repeat(MAX_BYTES)}, "history": []}) };
        assert_eq!(push(&Doc::default(), big), Err(PushError::Invalid));
    }
}
