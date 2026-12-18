//! HTTP for the platform APIs: only https to the trusted hosts of the downloader, JSON bodies up to 16 MB, retries on
//! 429/5xx, an answer cache with a time-to-live per request (failures are never cached, Java `ApiCache`) and an
//! optional request budget per minute (Modrinth asks for at most 300; Lumora stays at 240). Header values (an API key
//! the player entered) are never logged.

use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use crate::game::download::TRUSTED_HOSTS;
use crate::game::error::{GResult, GameError};

const MAX_BODY: usize = 16 * 1024 * 1024;
const ATTEMPTS: u32 = 3;

/// A failed request: the HTTP status (when there was one) and a readable detail.
#[derive(Debug)]
pub struct ApiError {
    pub status: Option<u16>,
    pub detail: String,
}

impl From<ApiError> for GameError {
    fn from(e: ApiError) -> Self {
        GameError::plain(e.detail)
    }
}

pub struct Api {
    http: reqwest::Client,
    allow_local: bool,
    cache: Mutex<Cache>,
    budget: Option<Mutex<VecDeque<Instant>>>,
    per_minute: usize,
}

impl Api {
    /// `per_minute` 0 = no request budget.
    pub fn new(http: reqwest::Client, cache_entries: usize, per_minute: usize) -> Self {
        Self {
            http,
            allow_local: false,
            cache: Mutex::new(Cache::new(cache_entries)),
            budget: (per_minute > 0).then(|| Mutex::new(VecDeque::new())),
            per_minute,
        }
    }

    #[cfg(test)]
    pub fn for_tests(per_minute: usize) -> Self {
        Self { allow_local: true, ..Self::new(reqwest::Client::new(), 100, per_minute) }
    }

    fn check(&self, url: &str) -> Result<(), ApiError> {
        let fail = || ApiError { status: None, detail: format!("Untrusted API address refused: {url}") };
        let u = url::Url::parse(url).map_err(|_| fail())?;
        let host = u.host_str().unwrap_or("");
        let local = self.allow_local && u.scheme() == "http" && (host == "127.0.0.1" || host == "localhost");
        if local || (u.scheme() == "https" && TRUSTED_HOSTS.contains(&host)) {
            Ok(())
        } else {
            Err(fail())
        }
    }

    /// GET, answered from the cache while younger than `ttl`.
    pub async fn get(&self, url: &str, ttl: Duration, headers: &[(&str, &str)]) -> Result<Arc<String>, ApiError> {
        self.cached(format!("GET {url}"), ttl, url, None, headers).await
    }

    /// POST of a JSON body, cached for five minutes (lookups by hash or id do not change faster).
    pub async fn post(&self, url: &str, json: &str, headers: &[(&str, &str)]) -> Result<Arc<String>, ApiError> {
        self.cached(format!("POST {url} {json}"), Duration::from_secs(300), url, Some(json), headers).await
    }

    async fn cached(&self, key: String, ttl: Duration, url: &str, json: Option<&str>, headers: &[(&str, &str)]) -> Result<Arc<String>, ApiError> {
        if let Some(hit) = self.cache.lock().unwrap().get(&key, ttl) {
            return Ok(hit);
        }
        let body = Arc::new(self.request(url, json, headers).await?);
        self.cache.lock().unwrap().put(key, body.clone());
        Ok(body)
    }

    async fn request(&self, url: &str, json: Option<&str>, headers: &[(&str, &str)]) -> Result<String, ApiError> {
        self.check(url)?;
        let mut last = ApiError { status: None, detail: String::new() };
        for attempt in 1..=ATTEMPTS {
            self.take_budget().await;
            let mut req = match json {
                Some(body) => self.http.post(url).header("Content-Type", "application/json").body(body.to_string()),
                None => self.http.get(url),
            };
            req = req.header("Accept", "application/json").timeout(Duration::from_secs(60));
            for (k, v) in headers {
                req = req.header(*k, *v);
            }
            match req.send().await {
                Ok(r) if r.status().is_success() => {
                    if r.content_length().is_some_and(|l| l > MAX_BODY as u64) {
                        return Err(ApiError { status: None, detail: format!("Answer of {} is too large", host_of(url)) });
                    }
                    match r.bytes().await {
                        Ok(b) if b.len() <= MAX_BODY => return Ok(String::from_utf8_lossy(&b).into_owned()),
                        Ok(_) => return Err(ApiError { status: None, detail: format!("Answer of {} is too large", host_of(url)) }),
                        Err(e) => last = ApiError { status: None, detail: format!("{}: {}", host_of(url), short(&e)) },
                    }
                }
                Ok(r) => {
                    let s = r.status().as_u16();
                    last = ApiError { status: Some(s), detail: format!("HTTP {s} from {}", host_of(url)) };
                    if !(s == 408 || s == 429 || s >= 500) {
                        return Err(last);
                    }
                    if s == 429 {
                        // honour Retry-After (seconds), at most 30 s
                        let wait = r.headers().get("retry-after").and_then(|v| v.to_str().ok()).and_then(|v| v.parse::<u64>().ok()).unwrap_or(2);
                        tokio::time::sleep(Duration::from_secs(wait.min(30))).await;
                        continue;
                    }
                }
                Err(e) => last = ApiError { status: None, detail: format!("{}: {}", host_of(url), short(&e)) },
            }
            if attempt < ATTEMPTS {
                tokio::time::sleep(Duration::from_millis(400 << attempt)).await;
            }
        }
        Err(last)
    }

    /// Waits until a request fits the budget of `per_minute` requests in the last 60 seconds.
    async fn take_budget(&self) {
        let Some(budget) = &self.budget else { return };
        loop {
            let wait = {
                let mut recent = budget.lock().unwrap();
                let now = Instant::now();
                while recent.front().is_some_and(|t| now.duration_since(*t) > Duration::from_secs(60)) {
                    recent.pop_front();
                }
                if recent.len() < self.per_minute {
                    recent.push_back(now);
                    return;
                }
                Duration::from_secs(60).saturating_sub(now.duration_since(*recent.front().unwrap())) + Duration::from_millis(5)
            };
            tokio::time::sleep(wait).await;
        }
    }
}

fn host_of(url: &str) -> String {
    url::Url::parse(url).ok().and_then(|u| u.host_str().map(str::to_string)).unwrap_or_else(|| "server".into())
}

fn short(e: &reqwest::Error) -> String {
    if e.is_timeout() {
        "timeout".into()
    } else if e.is_connect() {
        "connection failed".into()
    } else {
        std::error::Error::source(e).map(|s| s.to_string()).unwrap_or_else(|| e.to_string())
    }
}

/// Least-recently-used answers with the time they were stored.
struct Cache {
    capacity: usize,
    tick: u64,
    map: HashMap<String, (Instant, u64, Arc<String>)>,
}

impl Cache {
    fn new(capacity: usize) -> Self {
        Self { capacity: capacity.max(1), tick: 0, map: HashMap::new() }
    }

    fn get(&mut self, key: &str, ttl: Duration) -> Option<Arc<String>> {
        self.tick += 1;
        let tick = self.tick;
        let entry = self.map.get_mut(key)?;
        if entry.0.elapsed() > ttl {
            self.map.remove(key);
            return None;
        }
        entry.1 = tick;
        Some(entry.2.clone())
    }

    fn put(&mut self, key: String, value: Arc<String>) {
        self.tick += 1;
        self.map.insert(key, (Instant::now(), self.tick, value));
        while self.map.len() > self.capacity {
            let oldest = self.map.iter().min_by_key(|(_, v)| v.1).map(|(k, _)| k.clone());
            match oldest {
                Some(k) => self.map.remove(&k),
                None => break,
            };
        }
    }
}

/// Percent-encoding for query values (`%20` for spaces, as the platforms expect).
pub fn enc(s: &str) -> String {
    url::form_urlencoded::byte_serialize(s.as_bytes()).collect::<String>().replace('+', "%20")
}

/// A JSON answer, or a readable error naming the platform.
pub fn parse(body: &str, what: &str) -> GResult<serde_json::Value> {
    serde_json::from_str(body).map_err(|e| GameError::plain(format!("Unexpected answer from {what}: {e}")))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cache_keeps_recent_and_expires() {
        let mut c = Cache::new(2);
        c.put("a".into(), Arc::new("1".into()));
        c.put("b".into(), Arc::new("2".into()));
        assert!(c.get("a", Duration::from_secs(60)).is_some());
        c.put("c".into(), Arc::new("3".into()));
        assert!(c.get("b", Duration::from_secs(60)).is_none(), "least recently used goes first");
        assert!(c.get("a", Duration::from_secs(60)).is_some());
        assert!(c.get("c", Duration::ZERO).is_none(), "expired");
    }

    #[test]
    fn refuses_untrusted_hosts() {
        let api = Api::new(reqwest::Client::new(), 10, 0);
        assert!(api.check("https://api.modrinth.com/v2/search").is_ok());
        assert!(api.check("http://api.modrinth.com/v2/search").is_err());
        assert!(api.check("https://evil.example/v2").is_err());
        assert!(api.check("http://127.0.0.1:1/x").is_err(), "local only in tests");
    }

    #[test]
    fn encodes_like_the_platforms_expect() {
        assert_eq!(enc("a b&c"), "a%20b%26c");
        assert_eq!(enc("[\"x\"]"), "%5B%22x%22%5D");
    }

    #[tokio::test]
    async fn caches_answers_and_retries_server_errors() {
        use wiremock::matchers::{method, path};
        use wiremock::{Mock, MockServer, ResponseTemplate};
        let server = MockServer::start().await;
        Mock::given(method("GET")).and(path("/x")).respond_with(ResponseTemplate::new(503)).up_to_n_times(1).mount(&server).await;
        Mock::given(method("GET")).and(path("/x")).respond_with(ResponseTemplate::new(200).set_body_string("{}")).expect(1).mount(&server).await;
        let api = Api::for_tests(0);
        let url = format!("{}/x", server.uri());
        assert_eq!(api.get(&url, Duration::from_secs(60), &[]).await.unwrap().as_str(), "{}");
        assert_eq!(api.get(&url, Duration::from_secs(60), &[]).await.unwrap().as_str(), "{}", "second answer from the cache");
        Mock::given(method("GET")).and(path("/missing")).respond_with(ResponseTemplate::new(404)).mount(&server).await;
        let e = api.get(&format!("{}/missing", server.uri()), Duration::from_secs(60), &[]).await.unwrap_err();
        assert_eq!(e.status, Some(404));
    }
}
