//! Виды соединений, добавленные для OMNIX, против настоящего Xray: им же пользуются сами серверы.
use super::*;
use base64::{Engine, engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD}};
use std::process::{Child, Command, Stdio};

struct Peer {
    child: Child,
    config: std::path::PathBuf,
    port: u16,
}
impl Drop for Peer {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = std::fs::remove_file(&self.config);
    }
}

async fn xray(stream: Value, target_port: u16) -> Option<Peer> {
    let binary = std::env::var_os("JARVIS_XRAY")?;
    let port = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
    let config = std::env::temp_dir().join(format!("omnix-road-{port}.json"));
    let settings = json!({"log":{"loglevel":"none"},
        "inbounds":[{"listen":"127.0.0.1","port":port,"protocol":"vless",
            "settings":{"clients":[{"id":UUID}],"decryption":"none"},"streamSettings":stream}],
        "outbounds":[{"protocol":"freedom","settings":{"finalRules":[
            {"action":"allow","ip":["127.0.0.1/32"],"port":target_port},{"action":"block"}]}}]});
    std::fs::write(&config, settings.to_string()).unwrap();
    let child = Command::new(binary).args(["run", "-c"]).arg(&config)
        .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).spawn().unwrap();
    let mut peer = Peer { child, config, port };
    for _ in 0..150 {
        assert!(peer.child.try_wait().unwrap().is_none(), "Xray exited before listening");
        if TcpStream::connect(("127.0.0.1", port)).await.is_ok() {
            return Some(peer);
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    panic!("Xray did not start");
}

/// Сайт, которым REALITY прикрывается.
async fn cover() -> std::net::SocketAddr {
    let acceptor = test_tls();
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    tokio::spawn(async move {
        while let Ok((socket, _)) = listener.accept().await {
            let acceptor = acceptor.clone();
            tokio::spawn(async move { let _ = acceptor.accept(socket).await; });
        }
    });
    address
}

async fn echo() -> u16 {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    tokio::spawn(async move {
        while let Ok((mut socket, _)) = listener.accept().await {
            tokio::spawn(async move {
                let (mut read, mut write) = socket.split();
                let _ = tokio::io::copy(&mut read, &mut write).await;
            });
        }
    });
    port
}

fn pem(kind: &str, der: &[u8]) -> Vec<String> {
    let text = STANDARD.encode(der);
    let body = text.as_bytes().chunks(64).map(|line| String::from_utf8(line.to_vec()).unwrap());
    std::iter::once(format!("-----BEGIN {kind}-----")).chain(body).chain([format!("-----END {kind}-----")]).collect()
}

/// Полмегабайта в обе стороны сразу, дважды: второе соединение идёт по тому же открытому пути.
async fn carries(link: &str, echo_port: u16) {
    let vpn = Vpn::new();
    let state = vpn.request(json!({"link": link})).await.unwrap();
    for _ in 0..2 {
        let mut socket = socks(&state, "127.0.0.1", echo_port).await;
        let payload: Vec<u8> = (0..524_288).map(|i| (i % 251) as u8).collect();
        let mut received = vec![0; payload.len()];
        let (mut read, mut write) = socket.split();
        let send = async { write.write_all(&payload).await.unwrap(); };
        let receive = async { read.read_exact(&mut received).await.unwrap(); };
        tokio::join!(send, receive);
        assert!(received == payload, "payload corrupted");
    }
    vpn.stop().await;
}

async fn check(security: &str, network: &str, settings: Value, query: &str) {
    if std::env::var_os("JARVIS_XRAY").is_none() {
        return;
    }
    tokio::time::timeout(Duration::from_secs(25), async {
        let echo_port = echo().await;
        let secret = x25519_dalek::StaticSecret::from([42; 32]);
        let public = URL_SAFE_NO_PAD.encode(x25519_dalek::PublicKey::from(&secret).as_bytes());
        let mut stream = json!({"network": network, "security": security});
        stream[format!("{network}Settings")] = settings;
        let keys = if security == "reality" {
            stream["realitySettings"] = json!({"dest": cover().await.to_string(), "serverNames": ["vpn.example.org"],
                "privateKey": URL_SAFE_NO_PAD.encode(secret.to_bytes()), "shortIds": ["0123456789abcdef"]});
            format!("&pbk={public}&sid=0123456789abcdef")
        } else {
            let own = rcgen::generate_simple_self_signed(vec!["vpn.example.org".into()]).unwrap();
            stream["tlsSettings"] = json!({"alpn": ["h2"], "certificates": [{
                "certificate": pem("CERTIFICATE", own.cert.der()),
                "key": pem("PRIVATE KEY", &own.signing_key.serialize_der())}]});
            "&allowInsecure=1".into()
        };
        let peer = xray(stream, echo_port).await.unwrap();
        for fingerprint in ["firefox", "chrome"] {
            let link = format!("vless://{UUID}@127.0.0.1:{}?type={network}&security={security}&sni=vpn.example.org&fp={fingerprint}{keys}{query}", peer.port);
            carries(&link, echo_port).await;
        }
    })
    .await
    .unwrap();
}

#[tokio::test]
async fn xhttp_over_reality_works_with_xray() {
    check("reality", "xhttp", json!({"path": "/edge"}), "&path=%2Fedge&host=vpn.example.org&mode=auto").await;
}

#[tokio::test]
async fn xhttp_packets_with_extra_settings_work_with_xray() {
    let extra = "%7B%22scMaxEachPostBytes%22%3A%2232768-65536%22%2C%22scMinPostsIntervalMs%22%3A%220-1%22%2C%22uplinkDataPlacement%22%3A%22body%22%2C%22uplinkHTTPMethod%22%3A%22POST%22%7D";
    check("tls", "xhttp", json!({"path": "/edge"}), &format!("&path=%2Fedge&mode=packet-up&extra={extra}")).await;
}

#[tokio::test]
async fn grpc_over_tls_works_with_xray() {
    check("tls", "grpc", json!({"serviceName": "edge"}), "&serviceName=edge&alpn=h2").await;
}

#[tokio::test]
async fn grpc_over_reality_works_with_xray() {
    check("reality", "grpc", json!({"serviceName": "edge one"}), "&serviceName=edge%20one").await;
}

#[tokio::test]
async fn grpc_multi_works_with_xray() {
    check("reality", "grpc", json!({"serviceName": "edge", "multiMode": true}), "&serviceName=edge&mode=multi").await;
}

#[test]
fn settings_that_would_silently_break_the_connection_are_refused() {
    let key = URL_SAFE_NO_PAD.encode([1u8; 32]);
    let base = format!("vless://{UUID}@example.org:443?sni=example.org");
    for refused in [
        "&type=grpc&serviceName=edge".to_string(),
        "&type=grpc&security=tls&serviceName=edge&alpn=http%2F1.1".into(),
        "&type=grpc&security=tls&serviceName=edge&flow=xtls-rprx-vision".into(),
        format!("&type=xhttp&security=reality&pbk={key}&mode=stream-up"),
        // Свои заголовки, своё место номера сессии и посылки меньше наших отправка частями не умеет.
        "&type=xhttp&security=tls&mode=packet-up&extra=%7B%22headers%22%3A%7B%22a%22%3A%22b%22%7D%7D".into(),
        "&type=xhttp&security=tls&mode=packet-up&extra=%7B%22sessionPlacement%22%3A%22cookie%22%7D".into(),
        "&type=xhttp&security=tls&mode=packet-up&extra=%7B%22scMaxEachPostBytes%22%3A1000%7D".into(),
    ] {
        assert!(Config::parse(&format!("{base}{refused}")).is_err(), "{refused}");
    }
    let config = Config::parse(&format!("{base}&type=xhttp&security=reality&pbk={key}&mode=auto")).unwrap();
    assert!(config.xhttp.unwrap().stream_one);
}
