//! Receives the OAuth redirect on `http://localhost:<port>/`. Listens on loopback only (127.0.0.1 and, when
//! available, ::1 on the same port). Requests without the expected `state` get 400 and are ignored, so another
//! local page cannot inject a code.

use std::collections::HashMap;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr};

use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc;
use tokio::task::JoinHandle;

use crate::i18n::{html, lang, t};

pub struct LoopbackReceiver {
    port: u16,
    rx: mpsc::Receiver<HashMap<String, String>>,
    tasks: Vec<JoinHandle<()>>,
}

impl LoopbackReceiver {
    pub async fn start(state: String) -> std::io::Result<Self> {
        let v4 = TcpListener::bind(SocketAddr::from((Ipv4Addr::LOCALHOST, 0))).await?;
        let port = v4.local_addr()?.port();
        let v6 = TcpListener::bind(SocketAddr::from((Ipv6Addr::LOCALHOST, port))).await.ok();
        let (tx, rx) = mpsc::channel(1);
        let mut tasks = vec![tokio::spawn(serve(v4, state.clone(), tx.clone()))];
        if let Some(v6) = v6 {
            tasks.push(tokio::spawn(serve(v6, state, tx)));
        }
        Ok(Self { port, rx, tasks })
    }

    pub fn redirect_uri(&self) -> String {
        format!("http://localhost:{}", self.port)
    }

    /// The query parameters of the first redirect with the right `state` (`None` if the receiver stopped).
    pub async fn next(&mut self) -> Option<HashMap<String, String>> {
        self.rx.recv().await
    }
}

impl Drop for LoopbackReceiver {
    fn drop(&mut self) {
        for t in &self.tasks {
            t.abort();
        }
    }
}

async fn serve(listener: TcpListener, state: String, tx: mpsc::Sender<HashMap<String, String>>) {
    loop {
        let Ok((stream, peer)) = listener.accept().await else { return };
        if !peer.ip().is_loopback() {
            continue;
        }
        if let Some(q) = handle(stream, &state).await {
            let _ = tx.send(q).await;
        }
    }
}

/// Answers one request; returns its query if it carries the expected state.
async fn handle(mut stream: TcpStream, state: &str) -> Option<HashMap<String, String>> {
    let mut buf = vec![0u8; 8192];
    let mut len = 0;
    // Read until the end of the request line (headers are not needed).
    let read = tokio::time::timeout(std::time::Duration::from_secs(10), async {
        while len < buf.len() {
            let n = stream.read(&mut buf[len..]).await.ok()?;
            if n == 0 {
                break;
            }
            len += n;
            if buf[..len].windows(2).any(|w| w == b"\r\n") {
                break;
            }
        }
        Some(())
    })
    .await;
    if read.is_err() {
        return None;
    }
    let text = String::from_utf8_lossy(&buf[..len]);
    let line = text.lines().next().unwrap_or("");
    let mut parts = line.split(' ');
    let (method, target) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""));
    let (path, query) = target.split_once('?').unwrap_or((target, ""));
    if method != "GET" || path != "/" {
        respond(&mut stream, 404, &t("auth.page.not_found", &[]), "").await;
        return None;
    }
    let q = parse_query(query);
    if q.get("state").map(String::as_str) != Some(state) {
        respond(&mut stream, 400, &t("auth.page.bad_request", &[]), &t("auth.page.bad_request.text", &[])).await;
        return None;
    }
    if q.contains_key("code") {
        respond(&mut stream, 200, &t("auth.page.success", &[]), &t("auth.page.success.text", &[])).await;
    } else {
        respond(&mut stream, 200, &t("auth.page.cancelled", &[]), &t("auth.page.cancelled.text", &[])).await;
    }
    Some(q)
}

pub fn parse_query(raw: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for (k, v) in url::form_urlencoded::parse(raw.as_bytes()) {
        out.entry(k.into_owned()).or_insert_with(|| v.into_owned());
    }
    out
}

async fn respond(stream: &mut TcpStream, status: u16, title: &str, text: &str) {
    let body = format!(
        "<!doctype html><html lang=\"{}\"><head><meta charset=\"utf-8\"><title>Lumora – {}</title><style>body{{font-family:Segoe UI,sans-serif;background:#070B14;color:#E8EEFA;display:flex;align-items:center;justify-content:center;height:100vh;margin:0}}div{{max-width:480px;padding:32px;background:#0D1424;border:1px solid #22314F;border-radius:12px}}h1{{color:#3B82F6;font-size:22px}}</style></head><body><div><h1>{}</h1><p>{}</p></div></body></html>",
        lang(),
        html(title),
        html(title),
        html(text)
    );
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        _ => "Not Found",
    };
    let head = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    let _ = stream.write_all(head.as_bytes()).await;
    let _ = stream.write_all(body.as_bytes()).await;
    let _ = stream.shutdown().await;
}

#[cfg(test)]
mod tests {
    use super::*;

    async fn get(port: u16, path: &str) -> (u16, String) {
        let mut s = TcpStream::connect(("127.0.0.1", port)).await.unwrap();
        s.write_all(format!("GET {path} HTTP/1.1\r\nHost: localhost\r\n\r\n").as_bytes()).await.unwrap();
        let mut out = String::new();
        s.read_to_string(&mut out).await.unwrap();
        (out[9..12].parse().unwrap(), out)
    }

    #[tokio::test]
    async fn accepts_only_matching_state() {
        let mut r = LoopbackReceiver::start("good".into()).await.unwrap();
        let port = r.port;
        assert!(r.redirect_uri().starts_with("http://localhost:"));
        assert_eq!(get(port, "/favicon.ico").await.0, 404);
        assert_eq!(get(port, "/?code=evil&state=bad").await.0, 400);
        let (status, body) = get(port, "/?code=abc&state=good").await;
        assert_eq!(status, 200);
        assert!(!body.contains("abc"));
        let q = r.next().await.unwrap();
        assert_eq!(q.get("code").map(String::as_str), Some("abc"));
    }

    #[test]
    fn query_decoding_keeps_first() {
        let q = parse_query("a=1&a=2&b=x%20y");
        assert_eq!(q["a"], "1");
        assert_eq!(q["b"], "x y");
    }
}
